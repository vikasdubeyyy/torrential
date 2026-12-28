package com.vikasdubey.torrential.engine;

import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.tracker.TrackerState;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.vikasdubey.torrential.dht.DhtNode;
import com.vikasdubey.torrential.download.DownloadListener;
import com.vikasdubey.torrential.download.PieceStore;
import com.vikasdubey.torrential.download.TorrentDownloader;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.peer.RateLimiter;
import com.vikasdubey.torrential.tracker.AnnounceEvent;
import com.vikasdubey.torrential.tracker.AnnounceRequest;
import com.vikasdubey.torrential.tracker.AnnounceResponse;
import com.vikasdubey.torrential.tracker.TrackerUrls;
import com.vikasdubey.torrential.upload.TorrentSeeder;
import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Runs one torrent end to end: listens for peers, announces to a tracker, downloads what is
 * missing, and then (optionally) keeps seeding until closed. The command line uses this class,
 * and a GUI can drive it the same way.
 *
 * <p>HTTP, HTTPS, and UDP trackers are supported. A tracker that cannot be reached is skipped,
 * and the first one that answers is used.
 */
public final class TorrentSession implements Closeable {

    /** How long closing waits for the trackers to hear that we left. */
    private static final Duration GOODBYE_WAIT = Duration.ofSeconds(1);

    /** The re-announce interval when a tracker does not give one. */
    static final Duration DEFAULT_ANNOUNCE_INTERVAL = Duration.ofMinutes(30);
    private static final int NUM_WANT = 50;

    private static final Logger LOG = Logger.getLogger(TorrentSession.class.getName());

    private final Torrent torrent;
    private final FileLayout layout;
    private final Path outputDirectory;
    private final PeerId ourId;
    private final int listenPort;
    private final int maxConnections;
    private final DownloadListener listener;
    private final DhtNode dht;
    private final PeerLedger ledger = new PeerLedger();
    private final CountDownLatch closed = new CountDownLatch(1);

    private volatile OwnAddress ownAddress = new OwnAddress(0, () -> null);
    private volatile TorrentSeeder seeder;
    private volatile TorrentDownloader downloader;
    private volatile PeerListener sharedListener;
    private volatile int announcePort;
    private volatile Duration chokingRound = TorrentSeeder.DEFAULT_ROUND;
    private volatile Observer observer = new Observer() { };
    private volatile ScheduledExecutorService announcer;
    private volatile Duration announceInterval = DEFAULT_ANNOUNCE_INTERVAL;
    private volatile boolean announcedStarted;
    private final Map<String, TrackerState> trackerStates = new ConcurrentHashMap<>();
    /** Whether any tracker has answered yet. Until one has, we are still announcing that we started. */
    private volatile boolean trackerAnswered;
    private volatile Duration peerRetry = TorrentDownloader.FIRST_PEER_RETRY;
    private final java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile RateLimiter downloadLimit = new RateLimiter(0);
    private volatile RateLimiter uploadLimit = new RateLimiter(0);

    /** Lets a manager follow a session's phases. Calls come from the thread that runs the session. */
    interface Observer {
        /** The files on disk were hashed; {@code verified} holds the pieces we already have. */
        default void checked(BitSet verified) { }

        /** The download phase ended with every piece verified. */
        default void downloaded() { }
    }

    /**
     * @param listenPort the port to accept peers on, which is also announced to the tracker. Use 0 for any free port.
     * @param maxConnections how many peers to download from at once
     * @param listener receives download progress from worker threads, so it must be thread-safe
     */
    public TorrentSession(Torrent torrent, Path outputDirectory, PeerId ourId, int listenPort, int maxConnections,
            DownloadListener listener) {
        this(torrent, outputDirectory, ourId, listenPort, maxConnections, listener, null);
    }

    /**
     * @param dht an optional DHT node. When given, peers are also looked up in the DHT, which lets a
     *        torrent without a working tracker still download, and seeding is announced to it.
     */
    public TorrentSession(Torrent torrent, Path outputDirectory, PeerId ourId, int listenPort, int maxConnections,
            DownloadListener listener, DhtNode dht) {
        this.torrent = torrent;
        this.layout = FileLayout.of(torrent.info());
        this.outputDirectory = outputDirectory;
        this.ourId = ourId;
        this.listenPort = listenPort;
        this.maxConnections = maxConnections;
        this.listener = listener;
        this.dht = dht;
    }

    /**
     * Caps how fast the session downloads and uploads. It applies at once, even while the session
     * is running, so it can be changed at any time.
     */
    public void setBandwidth(Bandwidth limits) {
        downloadLimit.setRate(limits.downloadBytesPerSecond());
        uploadLimit.setRate(limits.uploadBytesPerSecond());
    }

    /** Uses limiters owned by a manager, so it can count bytes and layer a global cap. Call before {@link #run}. */
    void useLimiters(RateLimiter download, RateLimiter upload) {
        this.downloadLimit = download;
        this.uploadLimit = upload;
    }

    /** Accepts peers through a listener shared with other torrents instead of opening a port. Call before {@link #run}. */
    void useListener(PeerListener listener) {
        this.sharedListener = listener;
    }

    /** How soon a download that is short of peers first asks for more. Only tests shorten it. */
    void peerRetry(Duration first) {
        this.peerRetry = first;
    }

    /** How often upload slots are re-decided. Only tests shorten it from the default ten seconds. */
    void chokingRound(Duration round) {
        this.chokingRound = round;
    }

    void observe(Observer observer) {
        this.observer = observer;
    }

    /** Peers connected right now, those we dialled and those that dialled us. */
    int peerCount() {
        TorrentDownloader d = downloader;
        TorrentSeeder s = seeder;
        return (d == null ? 0 : d.connectedCount()) + (s == null ? 0 : s.connectionCount());
    }

    /** Every connected peer, dialled or incoming. */
    List<PeerInfo> peers() {
        TorrentDownloader d = downloader;
        TorrentSeeder s = seeder;
        List<PeerInfo> all = new ArrayList<>(d == null ? List.of() : d.peers());
        if (s != null) {
            all.addAll(s.peers());
        }
        return all;
    }

    /** The torrent's trackers, each with the outcome of its last announce. */
    List<TrackerState> trackers() {
        List<URI> urls;
        try {
            urls = trackerUrls();
        } catch (IOException noTracker) {
            return List.of();
        }
        return urls.stream()
                .map(url -> trackerStates.getOrDefault(url.toString(),
                        new TrackerState(url.toString(), "Not contacted yet", -1, -1)))
                .toList();
    }

    /** Peers we download from that have every piece. */
    int seedCount() {
        TorrentDownloader d = downloader;
        return d == null ? 0 : d.seedCount();
    }

    /**
     * Downloads whatever is missing. Then it either returns, or keeps seeding until
     * {@link #close} is called. A complete download on disk needs no tracker to finish.
     *
     * @param seedAfterDownload if true, keep serving pieces, and keep announcing, until {@link #close}
     * @throws IOException if the download cannot complete, or the port cannot be opened
     */
    public void run(boolean seedAfterDownload) throws IOException {
        PieceStore store = new PieceStore(layout, outputDirectory);
        BitSet verified = store.verifiedPieces();
        boolean complete = verified.cardinality() == layout.pieceCount();
        observer.checked((BitSet) verified.clone());

        PeerListener shared = sharedListener;
        TorrentSeeder localSeeder = new TorrentSeeder(torrent, store, ourId, ledger, verified, chokingRound, uploadLimit);
        seeder = localSeeder;
        if (shared != null) {
            announcePort = shared.port();
            localSeeder.startShared();
            shared.register(torrent.infoHash(), localSeeder);
        } else {
            ServerSocket server = new ServerSocket(listenPort);
            announcePort = server.getLocalPort();
            localSeeder.start(server);
        }
        ownAddress = new OwnAddress(announcePort, () -> dht == null ? null : dht.externalAddress().orElse(null));
        try {
            if (!complete) {
                List<InetSocketAddress> peers = discoverPeers(verified);
                TorrentDownloader running =
                        new TorrentDownloader(torrent, outputDirectory, ourId, withSeeding(localSeeder), ledger, downloadLimit);
                downloader = running;
                running.excludePeers(ownAddress::isOurs);
                running.rediscoverPeers(() -> morePeers(bytesLeft(localSeeder.verifiedPieces())), peerRetry);
                localSeeder.shareKnownPeersFrom(running::knownPeers);
                running.download(peers, maxConnections, verified);
                observer.downloaded();
                tryAnnounce(AnnounceEvent.COMPLETED, 0);
            } else if (seedAfterDownload) {
                tryAnnounce(AnnounceEvent.STARTED, 0);
            }
            if (seedAfterDownload) {
                announceToDht();
                scheduleReannounce();
                awaitClose();
            }
        } finally {
            close();
        }
    }

    /** Stops seeding and downloading, and tells the tracker we have left. Safe to call more than once. */
    @Override
    public void close() throws IOException {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService running = announcer;
        if (running != null) {
            running.shutdownNow();
        }
        PeerListener shared = sharedListener;
        if (shared != null && seeder != null) {
            shared.unregister(torrent.infoHash(), seeder);
        }
        if (announcedStarted) {
            // A tracker that is slow or unreachable must not hold up closing, so the goodbye finishes on its own.
            Thread goodbye = Thread.ofVirtual().start(() -> tryAnnounce(AnnounceEvent.STOPPED, 0));
            try {
                goodbye.join(GOODBYE_WAIT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        TorrentSeeder current = seeder;
        if (current != null) {
            current.close();
        }
        closed.countDown();
    }

    /** Reports every verified piece to the seeder, so it can serve it and send have messages. */
    private DownloadListener withSeeding(TorrentSeeder target) {
        return new DownloadListener() {
            @Override
            public void pieceVerified(int pieceIndex, int completedPieces, int totalPieces) {
                target.pieceCompleted(pieceIndex);
                listener.pieceVerified(pieceIndex, completedPieces, totalPieces);
            }

            @Override
            public void peerFailed(InetSocketAddress peer, String reason) {
                listener.peerFailed(peer, reason);
            }
        };
    }

    private void awaitClose() throws IOException {
        try {
            closed.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("seeding interrupted");
        }
    }

    /** Announces to the trackers, and where a tracker's interval is known, remembers it for the re-announces. */
    private AnnounceResponse announce(AnnounceEvent event, long left) throws IOException {
        if (event == AnnounceEvent.STARTED) {
            // Set before the request goes out: a close that arrives mid-request must still say goodbye.
            announcedStarted = true;
        }
        AnnounceRequest request = new AnnounceRequest(torrent.infoHash(), ourId, announcePort,
                0, 0, left, event, NUM_WANT);
        AnnounceResponse response = TrackerUrls.announce(trackerUrls(), request,
                state -> trackerStates.put(state.url(), state));
        trackerAnswered = true;
        if (response.intervalSeconds() > 0) {
            announceInterval = Duration.ofSeconds(response.intervalSeconds());
        }
        return response;
    }

    /**
     * Peers from the trackers and from the DHT. A download needs at least one of them, so a tracker
     * failure is reported only when the DHT found nobody either.
     */
    private List<InetSocketAddress> discoverPeers(BitSet verified) throws IOException {
        Set<InetSocketAddress> peers = new LinkedHashSet<>();
        IOException trackerFailure = null;
        try {
            peers.addAll(announce(AnnounceEvent.STARTED, bytesLeft(verified)).peers());
        } catch (IOException noTracker) {
            LOG.info("tracker announce failed: " + noTracker.getMessage());
            trackerFailure = noTracker;
        }
        if (dht != null) {
            peers.addAll(dht.findPeers(torrent.infoHash()));
        }
        int found = peers.size();
        peers.removeIf(ownAddress::isOurs);
        if (found != peers.size()) {
            LOG.info("left out our own address from " + found + " peers");
        }
        if (peers.isEmpty() && torrent.webSeeds().isEmpty()) {
            throw trackerFailure != null ? trackerFailure : new IOException("no peers from the trackers or the DHT");
        }
        LOG.info("found " + peers.size() + " peers");
        return List.copyOf(peers);
    }

    /** Asks the trackers and the DHT again, for a download that is short of peers. */
    private List<InetSocketAddress> morePeers(long left) {
        Set<InetSocketAddress> peers = new LinkedHashSet<>();
        try {
            peers.addAll(announce(trackerAnswered ? AnnounceEvent.NONE : AnnounceEvent.STARTED, left).peers());
        } catch (IOException noTracker) {
            LOG.fine("tracker announce failed: " + noTracker.getMessage());
        }
        if (dht != null && !Thread.currentThread().isInterrupted()) {
            peers.addAll(dht.findPeers(torrent.infoHash()));
        }
        return List.copyOf(peers);
    }

    /** Tells the DHT that we serve this torrent, so other nodes can find us. */
    private void announceToDht() {
        if (dht != null) {
            dht.announce(torrent.infoHash(), announcePort);
        }
    }

    /** Like {@link #announce}, but a failure is ignored. Used when the download no longer needs the tracker. */
    private void tryAnnounce(AnnounceEvent event, long left) {
        try {
            announce(event, left);
        } catch (IOException ignored) {
            LOG.fine("announce failed: " + ignored.getMessage());
            // We are already seeding, so the next re-announce will try again.
        }
    }

    /** Re-announces on the tracker's interval, so other peers keep finding us. */
    private void scheduleReannounce() {
        Duration interval = announceInterval;
        ScheduledExecutorService scheduled = Executors.newSingleThreadScheduledExecutor();
        announcer = scheduled;
        scheduled.scheduleAtFixedRate(() -> {
            tryAnnounce(AnnounceEvent.NONE, 0);
            announceToDht();
        }, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Bytes still missing, counted from the pieces we do not have. */
    private long bytesLeft(BitSet verified) {
        long left = 0;
        for (int i = 0; i < layout.pieceCount(); i++) {
            if (!verified.get(i)) {
                left += layout.pieceLength(i);
            }
        }
        return left;
    }

    /** The trackers in the torrent, with the main one first. */
    private List<URI> trackerUrls() throws IOException {
        List<String> urls = new ArrayList<>();
        if (torrent.announce() != null) {
            urls.add(torrent.announce());
        }
        for (List<String> tier : torrent.announceList()) {
            urls.addAll(tier);
        }
        List<URI> supported = TrackerUrls.supported(urls);
        if (supported.isEmpty()) {
            throw new IOException("torrent has no HTTP, HTTPS, or UDP tracker");
        }
        return supported;
    }
}
