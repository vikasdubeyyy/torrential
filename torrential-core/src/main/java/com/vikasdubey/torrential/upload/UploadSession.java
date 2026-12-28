package com.vikasdubey.torrential.upload;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.BencodeException;
import com.vikasdubey.torrential.download.PeerExchange;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerMessage;
import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.peer.TransferMeter;
import java.util.BitSet;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

/**
 * One connected peer that may download from us. Answers its requests while we have unchoked
 * it, and ignores requests that are invalid or arrive while it is choked. Peers that support
 * extensions also get the torrent's metadata on request (BEP 9).
 *
 * <p>Choking state is changed by the seeder's choking round, from another thread, so the
 * choking field is volatile and the state change is synchronized.
 */
final class UploadSession {

    /** The extended-handshake ID. Every extension message names an ID, and 0 is the handshake. */
    private static final int EXTENDED_HANDSHAKE = 0;

    /** The ID we advertise for ut_metadata. Peers send their metadata requests with it. */
    static final int OUR_METADATA_ID = 1;

    private static final int METADATA_REQUEST = 0;
    private static final int METADATA_DATA = 1;
    private static final int METADATA_REJECT = 2;

    private final PeerConnection connection;
    private final TorrentSeeder seeder;
    private volatile boolean interested;
    private volatile boolean choking = true;
    private volatile long lastUnchokedRound = -1;
    /** The ID the peer advertised for ut_metadata, or 0 if it has not said. */
    private volatile int peerMetadataId;
    /** The ID the peer advertised for ut_pex, or 0 if it does not exchange peers. */
    private volatile int peerExchangeId;
    private final TransferMeter sent = new TransferMeter();
    /** The pieces the peer says it has. Touched only by the thread in {@link #run}. */
    private final BitSet remotePieces = new BitSet();
    private volatile int remotePieceCount;

    UploadSession(PeerConnection connection, TorrentSeeder seeder) {
        this.connection = connection;
        this.seeder = seeder;
    }

    /** Sends our bitfield, then answers the peer until it disconnects. */
    void run() throws IOException {
        connection.send(new PeerMessage.Bitfield(seeder.bitfield()));
        if (connection.remoteHandshake().supportsExtensionProtocol()) {
            connection.send(new PeerMessage.Extended(EXTENDED_HANDSHAKE, extendedHandshake()));
        }
        while (true) {
            PeerMessage message = connection.receive();
            switch (message) {
                case PeerMessage.Interested i -> interested = true;
                case PeerMessage.NotInterested n -> interested = false;
                case PeerMessage.Request r -> serve(r);
                case PeerMessage.Extended e -> handleExtension(e);
                case PeerMessage.Bitfield b -> learnPieces(b.bits());
                case PeerMessage.Have h -> learnPiece(h.pieceIndex());
                default -> { }
            }
        }
    }

    /**
     * Tells the peer about other peers, if it exchanges peers with us. Nothing is sent to a peer
     * that did not advertise ut_pex in its handshake.
     */
    void sharePeers(List<InetSocketAddress> peers) throws IOException {
        if (peerExchangeId == 0 || peers.isEmpty()) {
            return;
        }
        connection.send(new PeerMessage.Extended(peerExchangeId, PeerExchange.message(peers)));
    }

    /** Sends a choke or unchoke, and only when the state actually changes. */
    synchronized void setChoking(boolean choke, long round) throws IOException {
        if (choke == choking) {
            return;
        }
        choking = choke;
        if (!choke) {
            lastUnchokedRound = round;
        }
        connection.send(choke ? new PeerMessage.Choke() : new PeerMessage.Unchoke());
    }

    /** Tells the peer we now have a piece. */
    void announceHave(int pieceIndex) throws IOException {
        connection.send(new PeerMessage.Have(pieceIndex));
    }

    boolean isInterested() {
        return interested;
    }

    long lastUnchokedRound() {
        return lastUnchokedRound;
    }

    /** The peer's ID from its handshake, which the ledger keys on. */
    PeerId remotePeerId() {
        return connection.remoteHandshake().peerId();
    }

    void close() throws IOException {
        connection.close();
    }

    private void serve(PeerMessage.Request request) throws IOException {
        if (choking || !seeder.canServe(request.pieceIndex(), request.begin(), request.length())) {
            return;
        }
        byte[] block = seeder.readBlock(request.pieceIndex(), request.begin(), request.length());
        seeder.throttleUpload(block.length);
        connection.send(new PeerMessage.Piece(request.pieceIndex(), request.begin(), block));
        seeder.recordSent(remotePeerId(), block.length);
        sent.add(block.length);
    }

    /** A snapshot for display. Safe to call from any thread. */
    PeerInfo info(int pieceTotal) {
        InetSocketAddress address = connection.remoteSocketAddress();
        return new PeerInfo(address.getHostString() + ":" + address.getPort(), PeerInfo.clientOf(remotePeerId()),
                (double) remotePieceCount / pieceTotal, 0, sent.bytesPerSecond());
    }

    /** Indexes come from the peer, so ones outside the torrent are ignored. */
    private void learnPiece(int index) {
        if (index >= 0 && index < seeder.pieceTotal()) {
            remotePieces.set(index);
            remotePieceCount = remotePieces.cardinality();
        }
    }

    private void learnPieces(byte[] bits) {
        for (int i = 0; i < seeder.pieceTotal() && i / 8 < bits.length; i++) {
            if ((bits[i / 8] & (0x80 >>> (i % 8))) != 0) {
                learnPiece(i);
            }
        }
    }

    /** Our extended handshake: the ID we use for metadata, and how big the metadata is. */
    private byte[] extendedHandshake() {
        return Bencode.encode(new BDict(Map.of(
                "m", new BDict(Map.of("ut_metadata", new BInteger(OUR_METADATA_ID))),
                "metadata_size", new BInteger(seeder.metadata().length))));
    }

    private void handleExtension(PeerMessage.Extended message) throws IOException {
        if (message.extendedId() == EXTENDED_HANDSHAKE) {
            learnMetadataId(message.payload());
            peerExchangeId = PeerExchange.remoteId(message.payload());
        } else if (message.extendedId() == OUR_METADATA_ID) {
            answerMetadataRequest(message.payload());
        }
    }

    /** Reads the peer's handshake, to find the ID it wants metadata replies sent to. */
    private void learnMetadataId(byte[] payload) {
        try {
            if (Bencode.decodePrefix(payload).value() instanceof BDict handshake
                    && handshake.entries().get("m") instanceof BDict supported
                    && supported.entries().get("ut_metadata") instanceof BInteger id
                    && id.value() > 0 && id.value() <= 255) {
                peerMetadataId = (int) id.value();
            }
        } catch (BencodeException malformed) {
            // A peer with a malformed handshake gets no metadata. Its other traffic is unaffected.
        }
    }

    /**
     * Answers one BEP 9 request with the requested piece, or with a reject if we cannot. Requests
     * from a peer that has not advertised an ID are ignored, because there is nowhere to reply.
     */
    private void answerMetadataRequest(byte[] payload) throws IOException {
        int replyId = peerMetadataId;
        if (replyId == 0) {
            return;
        }
        BDict request;
        try {
            if (!(Bencode.decodePrefix(payload).value() instanceof BDict dict)) {
                return;
            }
            request = dict;
        } catch (BencodeException malformed) {
            return;
        }
        if (intAt(request, "msg_type") != METADATA_REQUEST) {
            return;
        }
        int piece = intAt(request, "piece");
        byte[] info = seeder.metadata();
        int pieces = (info.length + METADATA_PIECE_SIZE - 1) / METADATA_PIECE_SIZE;
        if (piece < 0 || piece >= pieces) {
            connection.send(new PeerMessage.Extended(replyId, reject(piece)));
            return;
        }

        int start = piece * METADATA_PIECE_SIZE;
        int length = Math.min(METADATA_PIECE_SIZE, info.length - start);
        byte[] header = Bencode.encode(new BDict(Map.of(
                "msg_type", new BInteger(METADATA_DATA),
                "piece", new BInteger(piece),
                "total_size", new BInteger(info.length))));
        byte[] body = ByteBuffer.allocate(header.length + length)
                .put(header)
                .put(info, start, length)
                .array();
        connection.send(new PeerMessage.Extended(replyId, body));
    }

    private static byte[] reject(int piece) {
        return Bencode.encode(new BDict(Map.of(
                "msg_type", new BInteger(METADATA_REJECT),
                "piece", new BInteger(piece))));
    }

    /** The integer under {@code key}, or -1 if it is missing or not an integer. */
    private static int intAt(BDict dict, String key) {
        BValue value = dict.entries().get(key);
        if (value instanceof BInteger integer && integer.value() >= 0 && integer.value() <= Integer.MAX_VALUE) {
            return (int) integer.value();
        }
        return -1;
    }

    /** Metadata is sent in 16 KiB pieces, as BEP 9 specifies. */
    static final int METADATA_PIECE_SIZE = 16 * 1024;
}
