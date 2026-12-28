package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.peer.TransferMeter;
import com.vikasdubey.torrential.peer.PeerMessage;
import com.vikasdubey.torrential.peer.RateLimiter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * One peer's state for a download: whether it is choking us, which pieces it has, and how
 * to fetch a piece from it. The peer is treated as untrusted, and data is checked before use.
 *
 * <p>Not thread-safe. One worker owns each session.
 */
final class PeerSession {

    private final PeerConnection connection;
    private final FileLayout layout;
    private final PiecePicker picker;
    private final Consumer<List<InetSocketAddress>> onPeers;
    private final RateLimiter downloadLimit;
    private int remoteExchangeId;
    private final BitSet pieces = new BitSet();
    private boolean choked = true;
    private boolean knowsPieces;
    private final TransferMeter received = new TransferMeter();
    /** How many pieces the peer has, published for other threads to read. */
    private volatile int pieceCount;
    /** Our own pieces that the peer has been told about. */
    private final BitSet told = new BitSet();
    private boolean reported;

    /**
     * @param onPeers receives the addresses a peer shares through peer exchange. Callers decide
     *        whether to connect to them.
     * @param downloadLimit caps how fast blocks are received
     */
    PeerSession(PeerConnection connection, FileLayout layout, PiecePicker picker,
            Consumer<List<InetSocketAddress>> onPeers, RateLimiter downloadLimit) {
        this.connection = connection;
        this.layout = layout;
        this.picker = picker;
        this.onPeers = onPeers;
        this.downloadLimit = downloadLimit;
    }

    /** A snapshot for display. Safe to call from any thread. */
    PeerInfo info(InetSocketAddress address, long uploadRate) {
        return new PeerInfo(address.getHostString() + ":" + address.getPort(), PeerInfo.clientOf(remotePeerId()),
                (double) pieceCount / layout.pieceCount(), received.bytesPerSecond(), uploadRate);
    }

    /**
     * Tells the peer which of our pieces it has not heard about yet. The first call sends a
     * bitfield, so make it before {@link #start}: a bitfield is only valid as the first message.
     * Later calls send one have message per new piece.
     */
    void report(BitSet have) throws IOException {
        if (!reported) {
            reported = true;
            if (!have.isEmpty()) {
                byte[] bits = new byte[(layout.pieceCount() + 7) / 8];
                for (int i = have.nextSetBit(0); i >= 0; i = have.nextSetBit(i + 1)) {
                    bits[i >> 3] |= (byte) (0x80 >>> (i & 7));
                }
                connection.send(new PeerMessage.Bitfield(bits));
            }
        } else {
            BitSet news = (BitSet) have.clone();
            news.andNot(told);
            for (int i = news.nextSetBit(0); i >= 0; i = news.nextSetBit(i + 1)) {
                connection.send(new PeerMessage.Have(i));
            }
        }
        told.or(have);
    }

    /** Withdraws this peer's pieces from availability. Call once, when the session ends. */
    void close() {
        for (int i = pieces.nextSetBit(0); i >= 0; i = pieces.nextSetBit(i + 1)) {
            picker.withdrawn(i);
        }
        pieces.clear();
    }

    /**
     * Opens the conversation: we say we are interested, and, if the peer supports extensions,
     * we send our extension handshake so it knows how to exchange peers with us.
     */
    void start() throws IOException {
        connection.send(new PeerMessage.Interested());
        if (connection.remoteHandshake().supportsExtensionProtocol()) {
            connection.send(new PeerMessage.Extended(0, PeerExchange.handshake()));
        }
    }

    /**
     * Tells the peer about other peers we are connected to. Ignored if the peer does not
     * exchange peers with us.
     */
    void sharePeers(List<InetSocketAddress> peers) throws IOException {
        if (remoteExchangeId == 0 || peers.isEmpty()) {
            return;
        }
        connection.send(new PeerMessage.Extended(remoteExchangeId, PeerExchange.message(peers)));
    }

    /** The peer's ID from its handshake. The ledger keys on it, so reciprocity follows the peer, not its address. */
    PeerId remotePeerId() {
        return connection.remoteHandshake().peerId();
    }

    boolean isUnchoked() {
        return !choked;
    }

    boolean peerHas(int pieceIndex) {
        return pieces.get(pieceIndex);
    }

    /**
     * True once the peer has told us which pieces it has, by a bitfield or a have message.
     * Until then, an empty set of pieces means "not heard yet", not "has nothing".
     */
    boolean knowsPieces() {
        return knowsPieces;
    }

    /** True once the peer has told us that it has every piece, which makes it a seed. */
    boolean hasEveryPiece() {
        return knowsPieces && pieces.cardinality() == layout.pieceCount();
    }

    /** True when the peer has the piece and is willing to send it. */
    boolean canRequest(int pieceIndex) {
        return !choked && pieces.get(pieceIndex);
    }

    /**
     * Waits up to {@code wait} for one message and applies it.
     *
     * @return {@code false} if the peer sent nothing in that time
     */
    boolean pump(Duration wait) throws IOException {
        PeerMessage message = connection.receive(wait);
        if (message == null) {
            return false;
        }
        apply(message);
        return true;
    }

    /**
     * Downloads one piece, verifies it, and returns its bytes. The caller must check
     * {@link #canRequest} first.
     *
     * @throws DownloadException if the peer chokes us, sends bad data, or runs past the timeout
     */
    byte[] downloadPiece(int pieceIndex, Duration timeout) throws IOException {
        if (!canRequest(pieceIndex)) {
            throw new IllegalStateException("piece " + pieceIndex + " is not requestable from this peer");
        }
        int length = layout.pieceLength(pieceIndex);
        Sha1Hash expected = layout.info().pieces().get(pieceIndex);
        long deadline = System.nanoTime() + timeout.toNanos();

        PieceBuffer buffer = new PieceBuffer(pieceIndex, length);
        for (int begin = 0; begin < length; begin += PieceBuffer.BLOCK_SIZE) {
            connection.send(new PeerMessage.Request(pieceIndex, begin, Math.min(PieceBuffer.BLOCK_SIZE, length - begin)));
        }
        while (!buffer.isComplete()) {
            PeerMessage message = nextBefore(deadline);
            if (message instanceof PeerMessage.Piece piece && piece.pieceIndex() == pieceIndex) {
                downloadLimit.acquire(piece.block().length);
                buffer.add(piece.begin(), piece.block());
                received.add(piece.block().length);
            } else if (message instanceof PeerMessage.Choke) {
                throw new DownloadException("peer choked us before piece " + pieceIndex + " finished");
            } else {
                apply(message);
            }
        }
        return buffer.verified(expected);
    }

    /** Time left before {@code deadline}, or a {@link DownloadException} if it has passed. */
    static Duration untilDeadline(long deadline) throws DownloadException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new DownloadException("peer did not finish in time");
        }
        return Duration.ofNanos(remaining);
    }

    private PeerMessage nextBefore(long deadline) throws IOException {
        PeerMessage message = connection.receive(untilDeadline(deadline));
        if (message == null) {
            throw new DownloadException("peer did not respond in time");
        }
        return message;
    }

    /** Keep-alives, unknown IDs, and the peer's own requests do not change this state. */
    private void apply(PeerMessage message) throws DownloadException {
        update(message);
        pieceCount = pieces.cardinality();
    }

    private void update(PeerMessage message) throws DownloadException {
        switch (message) {
            case PeerMessage.Choke c -> choked = true;
            case PeerMessage.Unchoke u -> choked = false;
            case PeerMessage.Bitfield b -> readBitfield(b.bits());
            case PeerMessage.Have h -> {
                if (h.pieceIndex() < layout.pieceCount()) {
                    advertise(h.pieceIndex());
                }
                knowsPieces = true;
            }
            case PeerMessage.Extended e -> handleExtension(e);
            default -> { }
        }
    }

    /**
     * Bit i (counting from the high bit of byte 0) is set when the peer has piece i.
     * Spare bits after the last piece are ignored.
     */
    private void readBitfield(byte[] bits) throws DownloadException {
        int expectedBytes = (layout.pieceCount() + 7) / 8;
        if (bits.length != expectedBytes) {
            throw new DownloadException("bitfield has " + bits.length + " bytes, expected " + expectedBytes);
        }
        for (int i = pieces.nextSetBit(0); i >= 0; i = pieces.nextSetBit(i + 1)) {
            picker.withdrawn(i);
        }
        pieces.clear();
        for (int i = 0; i < layout.pieceCount(); i++) {
            if ((bits[i >> 3] & (0x80 >>> (i & 7))) != 0) {
                advertise(i);
            }
        }
        knowsPieces = true;
    }

    /** Extension ID 0 is the peer's handshake, which tells us which ID it uses for peer exchange. */
    private void handleExtension(PeerMessage.Extended message) {
        if (message.extendedId() == 0) {
            remoteExchangeId = PeerExchange.remoteId(message.payload());
        } else if (message.extendedId() == PeerExchange.OUR_ID) {
            onPeers.accept(PeerExchange.parse(message.payload()));
        }
    }

    /** Records that this peer has the piece, once. Repeats are not counted twice. */
    private void advertise(int pieceIndex) {
        if (!pieces.get(pieceIndex)) {
            pieces.set(pieceIndex);
            picker.advertised(pieceIndex);
        }
    }
}
