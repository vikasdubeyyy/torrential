package com.vikasdubey.torrential.upload;

import com.vikasdubey.torrential.download.PieceStore;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.peer.RateLimiter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Accepts inbound peers and uploads the pieces we have to them.
 *
 * <p>Every round, the seeder chooses which interested peers to unchoke (see {@link Choker}).
 * Callers report each verified piece through {@link #pieceCompleted}, so the seeder can serve it
 * and tell connected peers with a {@code have} message. The seeder does not download anything.
 * Pair it with a {@code TorrentDownloader} that shares the same {@link PeerLedger}.
 *
 * <p>Only one torrent is served, and each connection is handled on a virtual thread.
 */
public final class TorrentSeeder implements Closeable {

    /** Requests start on this boundary. It is the usual block size, so most peers never see a difference. */
    static final int BLOCK_ALIGNMENT = 16 * 1024;

    /** The largest block we will send. Some clients ask for 32 or 64 KiB, so we allow up to 128 KiB. */
    static final int MAX_REQUEST_LENGTH = 128 * 1024;

    /** Connections beyond this are refused, so a flood of peers cannot exhaust threads and sockets. */
    static final int MAX_CONNECTIONS = 50;

    /** Peer lists go out once every this many choking rounds, about a minute at the default round length. */
    static final int PEX_EVERY_ROUNDS = 6;

    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_ROUND = Duration.ofSeconds(10);

    private static final Logger LOG = Logger.getLogger(TorrentSeeder.class.getName());

    private final Torrent torrent;
    private final FileLayout layout;
    private final PieceStore store;
    private final PeerId ourId;
    private final PeerLedger ledger;
    private final Duration round;
    private final RateLimiter uploadLimit;
    private volatile Supplier<List<InetSocketAddress>> knownPeers = List::of;
    private final Set<UploadSession> sessions = ConcurrentHashMap.newKeySet();
    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final BitSet have;
    private final byte[] infoDictionary;
    private long roundNumber;
    private ServerSocket listener;

    /**
     * @param initialHave pieces we already have, such as those verified on disk at start-up
     * @param round how often the choking decisions are made
     */
    public TorrentSeeder(Torrent torrent, PieceStore store, PeerId ourId, PeerLedger ledger,
            BitSet initialHave, Duration round) {
        this(torrent, store, ourId, ledger, initialHave, round, RateLimiter.UNLIMITED);
    }

    /**
     * @param uploadLimit caps how fast blocks are sent, shared by every connected peer
     */
    public TorrentSeeder(Torrent torrent, PieceStore store, PeerId ourId, PeerLedger ledger,
            BitSet initialHave, RateLimiter uploadLimit) {
        this(torrent, store, ourId, ledger, initialHave, DEFAULT_ROUND, uploadLimit);
    }

    /**
     * @param round how often the choking decisions are made
     * @param uploadLimit caps how fast blocks are sent, shared by every connected peer
     */
    public TorrentSeeder(Torrent torrent, PieceStore store, PeerId ourId, PeerLedger ledger,
            BitSet initialHave, Duration round, RateLimiter uploadLimit) {
        this.torrent = torrent;
        this.layout = FileLayout.of(torrent.info());
        this.store = store;
        this.ourId = ourId;
        this.ledger = ledger;
        this.round = round;
        this.uploadLimit = uploadLimit;
        this.have = (BitSet) initialHave.clone();
        this.infoDictionary = torrent.infoDictionary();
    }

    public TorrentSeeder(Torrent torrent, PieceStore store, PeerId ourId, PeerLedger ledger, BitSet initialHave) {
        this(torrent, store, ourId, ledger, initialHave, DEFAULT_ROUND);
    }

    /** Starts accepting peers on {@code listener} and making choking rounds. Returns at once. */
    public void start(ServerSocket listener) {
        this.listener = listener;
        threads.submit(this::acceptLoop);
        scheduler.scheduleAtFixedRate(this::chokingRound, round.toMillis(), round.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Starts making choking rounds without a listening socket of its own. Peers are handed in
     * through {@link #accept}, by a listener shared with other torrents. Returns at once.
     */
    public void startShared() {
        scheduler.scheduleAtFixedRate(this::chokingRound, round.toMillis(), round.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Serves a peer that connected to a shared listener and asked for this torrent. The caller has
     * read exactly the peer's handshake ({@link com.vikasdubey.torrential.peer.Handshake#LENGTH} bytes)
     * and passes it in. The socket is closed when the session ends, or at once if we are full.
     */
    public void accept(Socket socket, byte[] handshakeBytes) {
        if (!slots.tryAcquire()) {
            closeQuietly(socket);
            return;
        }
        try {
            threads.submit(() -> handle(socket, handshakeBytes));
        } catch (RuntimeException closed) {
            slots.release();
            closeQuietly(socket);
        }
    }

    /** How many peers are connected to us right now. */
    public int connectionCount() {
        return sessions.size();
    }

    /**
     * Records that we now have a verified piece, and tells every connected peer.
     * Call it from the downloader's listener after a piece is written.
     */
    public void pieceCompleted(int pieceIndex) {
        synchronized (this) {
            if (have.get(pieceIndex)) {
                return;
            }
            have.set(pieceIndex);
        }
        for (UploadSession session : sessions) {
            try {
                session.announceHave(pieceIndex);
            } catch (IOException e) {
                dropQuietly(session);
            }
        }
    }

    /** The peers that connected to us. */
    public List<PeerInfo> peers() {
        return sessions.stream().map(session -> session.info(layout.pieceCount())).toList();
    }

    int pieceTotal() {
        return layout.pieceCount();
    }

    /** The pieces we have and can serve: a copy. */
    public synchronized BitSet verifiedPieces() {
        return (BitSet) have.clone();
    }

    /** The bitfield to send to a new peer: one bit per piece, high bit first. */
    synchronized byte[] bitfield() {
        byte[] bits = new byte[(layout.pieceCount() + 7) / 8];
        for (int i = have.nextSetBit(0); i >= 0; i = have.nextSetBit(i + 1)) {
            bits[i >> 3] |= (byte) (0x80 >>> (i & 7));
        }
        return bits;
    }

    /** True when a request names a block we have and are allowed to send. */
    synchronized boolean canServe(int pieceIndex, int begin, int length) {
        return pieceIndex >= 0 && pieceIndex < layout.pieceCount()
                && have.get(pieceIndex)
                && begin >= 0 && begin % BLOCK_ALIGNMENT == 0
                && length > 0 && length <= MAX_REQUEST_LENGTH
                && begin + length <= layout.pieceLength(pieceIndex);
    }

    /**
     * The raw info dictionary, for peers that ask for the torrent's metadata (BEP 9). The array
     * is shared, so callers must only read it.
     */
    byte[] metadata() {
        return infoDictionary;
    }

    byte[] readBlock(int pieceIndex, int begin, int length) throws IOException {
        return store.readBlock(pieceIndex, begin, length);
    }

    /** Waits until the upload budget covers {@code bytes} more. Called before each block is sent. */
    void throttleUpload(int bytes) throws InterruptedIOException {
        uploadLimit.acquire(bytes);
    }

    void recordSent(PeerId peer, long bytes) {
        ledger.sentTo(peer, bytes);
    }

    private void acceptLoop() {
        while (!listener.isClosed()) {
            Socket socket;
            try {
                socket = listener.accept();
            } catch (IOException closed) {
                return;
            }
            if (!slots.tryAcquire()) {
                closeQuietly(socket);
                continue;
            }
            threads.submit(() -> handle(socket, null));
        }
    }

    /** @param handshakeBytes the peer's handshake if the listener already read it, or null to read it here */
    private void handle(Socket socket, byte[] handshakeBytes) {
        try (socket) {
            PeerConnection connection = handshakeBytes == null
                    ? PeerConnection.accept(socket, torrent.infoHash(), ourId, HANDSHAKE_TIMEOUT, true)
                    : PeerConnection.accept(socket, handshakeBytes, torrent.infoHash(), ourId, true);
            UploadSession session = new UploadSession(connection, this);
            sessions.add(session);
            try {
                session.run();
            } finally {
                sessions.remove(session);
            }
        } catch (IOException endOfSession) {
            LOG.fine("peer session ended: " + endOfSession.getMessage());
            // A failed handshake, a disconnect, or a silent peer all end the session the same way.
        } finally {
            slots.release();
        }
    }

    /** Chooses who may download from us, then sends the choke and unchoke messages that change. */
    private void chokingRound() {
        List<UploadSession> interested = new ArrayList<>();
        for (UploadSession session : sessions) {
            if (session.isInterested()) {
                interested.add(session);
            }
        }
        Set<UploadSession> chosen = Choker.choose(
                interested,
                session -> ledger.receivedFrom(session.remotePeerId()),
                UploadSession::lastUnchokedRound,
                roundNumber);

        for (UploadSession session : sessions) {
            try {
                session.setChoking(!chosen.contains(session), roundNumber);
            } catch (IOException e) {
                dropQuietly(session);
            }
        }
        if (roundNumber % PEX_EVERY_ROUNDS == 0) {
            sharePeers();
        }
        roundNumber++;
        ledger.decay();
    }

    /** Sends our list of known peers to every connected peer that exchanges peers with us. */
    private void sharePeers() {
        List<InetSocketAddress> peers = knownPeers.get();
        for (UploadSession session : sessions) {
            try {
                session.sharePeers(peers);
            } catch (IOException e) {
                dropQuietly(session);
            }
        }
    }

    /**
     * Where the peers we share through peer exchange come from. Call it before the download
     * starts, so the list includes the peers it finds.
     */
    public void shareKnownPeersFrom(Supplier<List<InetSocketAddress>> source) {
        this.knownPeers = source;
    }

    private void dropQuietly(UploadSession session) {
        sessions.remove(session);
        try {
            session.close();
        } catch (IOException ignored) {
            // The connection is already broken, which is why it is being dropped.
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Refusing a connection is best effort.
        }
    }

    @Override
    public void close() throws IOException {
        scheduler.shutdownNow();
        if (listener != null) {
            listener.close();
        }
        for (UploadSession session : sessions) {
            dropQuietly(session);
        }
        threads.close();
    }
}
