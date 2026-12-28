package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.peer.RateLimiter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Downloads a whole torrent from several peers at once.
 *
 * <p>Each worker takes one peer at a time from a shared queue, claims pieces from a shared
 * {@link PiecePicker}, and writes each verified piece to disk. A failed peer is dropped and
 * its piece goes back to the pool. Pieces already on disk and verified are skipped, so an
 * interrupted download can be restarted. The engine does not talk to trackers: callers supply
 * the peer addresses, so the engine stays independent of how they were found.
 */
public final class TorrentDownloader {

    private static final Logger LOG = Logger.getLogger(TorrentDownloader.class.getName());

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration PIECE_TIMEOUT = Duration.ofSeconds(60);
    /** How long a worker waits for a message before it checks whether it should keep waiting. */
    static final Duration POLL = Duration.ofSeconds(1);
    /** A peer that gives us nothing useful for this long is dropped. */
    static final Duration IDLE_LIMIT = Duration.ofMinutes(3);
    /** How often each connection shares the peers we are connected to (BEP 11 suggests about once a minute). */
    static final Duration PEX_INTERVAL = Duration.ofMinutes(1);
    /** Peers accepted from peer exchange, in total. Stops a hostile peer from flooding the queue. */
    static final int MAX_KNOWN_PEERS = 2000;
    /**
     * A web seed that fails this many pieces in a row is given up on, so it cannot stall the download.
     * With the backoff below, that is about a minute of trying, not a burst of instant retries.
     */
    static final int WEB_SEED_FAILURE_LIMIT = 8;
    /** The wait after a web seed's first failure. Each further failure in a row doubles it. */
    static final Duration WEB_SEED_BACKOFF = Duration.ofSeconds(1);
    /** No wait after a web seed failure is longer than this. */
    static final Duration WEB_SEED_MAX_BACKOFF = Duration.ofSeconds(16);

    /** The wait before the first time we ask for more peers. It doubles each time after that. */
    public static final Duration FIRST_PEER_RETRY = Duration.ofSeconds(30);
    /** We never wait longer than this between two requests for more peers. */
    static final Duration MAX_PEER_RETRY = Duration.ofMinutes(5);
    /** With at least this many peers connected, or every slot taken, we do not ask for more. */
    static final int FEW_PEERS = 5;

    private final Torrent torrent;
    private final FileLayout layout;
    private final PieceStore writer;
    private final PeerId ourId;
    private final DownloadListener listener;
    /** The queue of peers to try. Set only while a download runs, so learned peers can be added. */
    private volatile Queue<InetSocketAddress> queue;
    private final Set<InetSocketAddress> known = ConcurrentHashMap.newKeySet();
    private final Set<InetSocketAddress> connected = ConcurrentHashMap.newKeySet();
    private final Set<InetSocketAddress> completePeers = ConcurrentHashMap.newKeySet();
    private final Map<InetSocketAddress, PeerSession> sessions = new ConcurrentHashMap<>();
    private final PeerLedger ledger;
    private final RateLimiter downloadLimit;
    private volatile Duration webSeedBackoff = WEB_SEED_BACKOFF;
    private volatile Predicate<InetSocketAddress> excluded = address -> false;
    private volatile Supplier<List<InetSocketAddress>> peerSource;
    private volatile Duration peerRetry = FIRST_PEER_RETRY;

    /**
     * @param outputDirectory where the files are written. Files go in a subdirectory named after the torrent.
     * @param listener receives progress from worker threads, so it must be thread-safe
     */
    public TorrentDownloader(Torrent torrent, Path outputDirectory, PeerId ourId, DownloadListener listener) {
        this(torrent, outputDirectory, ourId, listener, new PeerLedger());
    }

    /**
     * @param ledger records what each peer sends us. Share it with a {@link com.vikasdubey.torrential.upload.TorrentSeeder}
     *        so uploads can reciprocate.
     */
    public TorrentDownloader(Torrent torrent, Path outputDirectory, PeerId ourId, DownloadListener listener,
            PeerLedger ledger) {
        this(torrent, outputDirectory, ourId, listener, ledger, RateLimiter.UNLIMITED);
    }

    /**
     * @param downloadLimit caps how fast blocks are received, shared by every peer we download from
     */
    public TorrentDownloader(Torrent torrent, Path outputDirectory, PeerId ourId, DownloadListener listener,
            PeerLedger ledger, RateLimiter downloadLimit) {
        this.torrent = torrent;
        this.layout = FileLayout.of(torrent.info());
        this.writer = new PieceStore(layout, outputDirectory);
        this.ourId = ourId;
        this.listener = listener;
        this.ledger = ledger;
        this.downloadLimit = downloadLimit;
    }

    /**
     * Never connects to addresses this test accepts, whether they were given to {@link #download} or
     * learned from other peers. The engine uses it to leave out its own address.
     */
    public void excludePeers(Predicate<InetSocketAddress> test) {
        this.excluded = test;
    }

    /**
     * While a download runs and few peers are connected, asks {@code source} for more. Peers that
     * failed earlier are tried again if it offers them. This does not keep a download alive on its
     * own: it still fails once every peer and web seed has given up. Call before {@link #download}.
     *
     * @param source may block, and is called from its own thread
     * @param firstWait how long to wait before the first call
     */
    public void rediscoverPeers(Supplier<List<InetSocketAddress>> source, Duration firstWait) {
        this.peerSource = source;
        this.peerRetry = firstWait;
    }

    /**
     * Downloads the whole torrent, or finishes one that was partly downloaded before. Blocks
     * until the download finishes or every peer has failed. A complete download on disk needs no peers.
     *
     * @param peers candidate addresses, tried in order
     * @param maxConnections at most this many peers are used at the same time
     * @throws IOException if the peers run out before the download is complete, or on a disk error
     */
    public void download(List<InetSocketAddress> peers, int maxConnections) throws IOException {
        download(peers, maxConnections, verifiedOnDisk());
    }

    /**
     * Like {@link #download(List, int)}, for a caller that already knows which pieces are on disk
     * and verified, so they are not hashed a second time.
     *
     * @param alreadyVerified the pieces to skip; it is copied
     */
    public void download(List<InetSocketAddress> peers, int maxConnections, BitSet alreadyVerified)
            throws IOException {
        if (maxConnections < 1) {
            throw new IllegalArgumentException("maxConnections must be at least 1: " + maxConnections);
        }
        PiecePicker picker = new PiecePicker(layout.pieceCount(), alreadyVerified);
        Set<InetSocketAddress> candidates = new LinkedHashSet<>(peers);
        candidates.removeIf(excluded);
        Queue<InetSocketAddress> queue = new ConcurrentLinkedQueue<>(candidates);
        int workers = Math.min(maxConnections, queue.size());
        known.addAll(candidates);
        this.queue = queue;

        try {
            if (!picker.allDone()) {
                try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                    List<WebSeed> seeds = webSeeds();
                    AtomicInteger active = new AtomicInteger(workers + seeds.size());
                    AtomicInteger peerWorkers = new AtomicInteger(workers);
                    CompletionService<Void> completion = new ExecutorCompletionService<>(pool);
                    for (int i = 0; i < workers; i++) {
                        completion.submit(peerWorker(queue, picker, active, peerWorkers), null);
                    }
                    for (WebSeed seed : seeds) {
                        completion.submit(counted(active, () -> workWebSeed(seed, picker, active)), null);
                    }
                    Supplier<List<InetSocketAddress>> source = peerSource;
                    Future<?> retry = source == null ? null
                            : pool.submit(() -> askForPeers(source, queue, picker, maxConnections));
                    try {
                        int running = workers + seeds.size();
                        while (running > 0) {
                            running -= awaitWorker(completion);
                            // Addresses that arrived after the workers ran out get new workers.
                            while (!picker.allDone() && peerWorkers.get() < maxConnections && !queue.isEmpty()) {
                                peerWorkers.incrementAndGet();
                                active.incrementAndGet();
                                completion.submit(peerWorker(queue, picker, active, peerWorkers), null);
                                running++;
                            }
                        }
                    } catch (IOException | RuntimeException failed) {
                        pool.shutdownNow();
                        throw failed;
                    } finally {
                        if (retry != null) {
                            retry.cancel(true);
                        }
                    }
                }
            }
        } finally {
            this.queue = null;
        }

        if (!picker.allDone()) {
            throw new IOException("download incomplete: " + picker.doneCount() + " of " + layout.pieceCount()
                    + " pieces; no remaining peer could supply the rest");
        }
        writer.finishFiles();
    }

    /**
     * Pieces already on disk that match their hash. Any piece that is missing, short, or wrong
     * is left out, so it gets downloaded again.
     */
    private BitSet verifiedOnDisk() throws IOException {
        return writer.verifiedPieces();
    }

    /**
     * Every peer we have connected to or learned about. Kept after the download ends, so a
     * seeder can keep sharing them through peer exchange.
     */
    public List<InetSocketAddress> knownPeers() {
        return List.copyOf(known);
    }

    /** How many peers we are connected to right now. */
    public int connectedCount() {
        return connected.size();
    }

    /** The peers we are connected to and have completed a handshake with. */
    public List<PeerInfo> peers() {
        return sessions.entrySet().stream().map(e -> e.getValue().info(e.getKey(), 0)).toList();
    }

    /** How many of the peers we are connected to have every piece. */
    public int seedCount() {
        return completePeers.size();
    }

    /**
     * Adds peers that another peer told us about, through peer exchange. Addresses already known
     * are ignored, and nothing is added when no download is running.
     */
    public void addPeers(Collection<InetSocketAddress> learned) {
        Queue<InetSocketAddress> current = queue;
        if (current == null) {
            return;
        }
        for (InetSocketAddress address : learned) {
            if (known.size() >= MAX_KNOWN_PEERS) {
                return;
            }
            if (!excluded.test(address) && known.add(address)) {
                current.add(address);
            }
        }
    }

    /** The usable web seeds from the torrent's url-list. Unusable URLs are logged and skipped. */
    private List<WebSeed> webSeeds() {
        if (torrent.webSeeds().isEmpty()) {
            return List.of();
        }
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        List<WebSeed> seeds = new ArrayList<>();
        for (String url : torrent.webSeeds()) {
            try {
                seeds.add(new WebSeed(url, layout, http));
            } catch (IllegalArgumentException unusable) {
                LOG.info("ignoring web seed " + url + ": " + unusable.getMessage());
            }
        }
        return seeds;
    }

    /** Sets the first web seed backoff, which tests shorten. */
    void setWebSeedBackoff(Duration first) {
        this.webSeedBackoff = first;
    }

    /**
     * How long a web seed waits after its {@code failures}-th failure in a row: {@code first} after
     * the first, doubling each time, never more than {@link #WEB_SEED_MAX_BACKOFF}.
     */
    static Duration backoffAfter(Duration first, int failures) {
        Duration wait = first;
        for (int i = 1; i < failures && wait.compareTo(WEB_SEED_MAX_BACKOFF) < 0; i++) {
            wait = wait.multipliedBy(2);
        }
        return wait.compareTo(WEB_SEED_MAX_BACKOFF) > 0 ? WEB_SEED_MAX_BACKOFF : wait;
    }

    /** Wraps a worker so {@code active} drops by one when it ends, however it ends. */
    private static Runnable counted(AtomicInteger active, Runnable worker) {
        return () -> {
            try {
                worker.run();
            } finally {
                active.decrementAndGet();
            }
        };
    }

    private Runnable peerWorker(Queue<InetSocketAddress> queue, PiecePicker picker, AtomicInteger active,
            AtomicInteger peerWorkers) {
        return counted(active, () -> {
            try {
                work(queue, picker);
            } finally {
                peerWorkers.decrementAndGet();
            }
        });
    }

    /** Queues peers from the source now and then, while the download is short of them. */
    private void askForPeers(Supplier<List<InetSocketAddress>> source, Queue<InetSocketAddress> queue,
            PiecePicker picker, int maxConnections) {
        Duration wait = peerRetry;
        while (!picker.allDone()) {
            try {
                Thread.sleep(wait.toMillis());
            } catch (InterruptedException finished) {
                return;
            }
            if (!queue.isEmpty() || connected.size() >= Math.min(FEW_PEERS, maxConnections)) {
                continue;
            }
            try {
                for (InetSocketAddress address : source.get()) {
                    boolean room = known.size() < MAX_KNOWN_PEERS || known.contains(address);
                    if (room && !excluded.test(address) && !connected.contains(address) && !queue.contains(address)) {
                        known.add(address);
                        queue.add(address);
                    }
                }
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "could not ask for more peers", e);
            }
            Duration doubled = wait.multipliedBy(2);
            wait = doubled.compareTo(MAX_PEER_RETRY) > 0 ? MAX_PEER_RETRY : doubled;
        }
    }

    /**
     * Waits briefly for a worker to end, and fails as soon as any one of them fails.
     *
     * @return how many workers ended: 0 or 1
     */
    private static int awaitWorker(CompletionService<Void> completion) throws IOException {
        Future<Void> ended;
        try {
            ended = completion.poll(POLL.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("download interrupted");
        }
        if (ended == null) {
            return 0;
        }
        awaitWorker(ended);
        return 1;
    }

    /**
     * Downloads pieces from one web seed. A web seed has every piece, so it claims any piece we
     * still need. A failed piece goes back to the pool, so another web seed or a peer can take it,
     * and this worker waits, longer after each failure in a row, before it tries again. It gives up
     * after {@link #WEB_SEED_FAILURE_LIMIT} failures in a row, and when the pieces left are held by
     * workers that have ended, since none of them will come back.
     *
     * @param active how many workers are still running, this one included
     */
    void workWebSeed(WebSeed seed, PiecePicker picker, AtomicInteger active) {
        int failures = 0;
        while (!picker.allDone() && failures < WEB_SEED_FAILURE_LIMIT) {
            // Read before claiming: if no other worker is running now, none can hand a piece back later.
            boolean othersRunning = active.get() > 1;
            OptionalInt claimed = picker.claim(piece -> true);
            if (claimed.isEmpty()) {
                if (!othersRunning) {
                    return;
                }
                // Every piece we still need is with another worker. Wait in case one is handed back.
                try {
                    Thread.sleep(POLL.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            int pieceIndex = claimed.getAsInt();
            try {
                byte[] data = seed.fetchPiece(pieceIndex);
                // Charge the limiter, which also counts the bytes for the speed readout, like a peer's blocks.
                downloadLimit.acquire(data.length);
                writer.write(pieceIndex, data);
                picker.complete(pieceIndex);
                listener.pieceVerified(pieceIndex, picker.doneCount(), layout.pieceCount());
                failures = 0;
                LOG.fine("web seed " + seed.url() + " supplied piece " + pieceIndex);
                continue;
            } catch (IOException e) {
                picker.release(pieceIndex);
                failures++;
                LOG.fine("web seed " + seed.url() + " failed on piece " + pieceIndex + ": " + e.getMessage());
            } catch (RuntimeException e) {
                picker.release(pieceIndex);
                failures++;
                LOG.log(Level.WARNING, "web seed " + seed.url() + " failed unexpectedly on piece " + pieceIndex, e);
            }
            if (failures < WEB_SEED_FAILURE_LIMIT) {
                try {
                    Thread.sleep(backoffAfter(webSeedBackoff, failures).toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Takes peers from the queue until the download is done or the queue is empty. */
    private void work(Queue<InetSocketAddress> peers, PiecePicker picker) {
        while (!picker.allDone()) {
            InetSocketAddress address = peers.poll();
            if (address == null) {
                return;
            }
            connected.add(address);
            try (PeerConnection connection = PeerConnection.open(address, torrent.infoHash(), ourId, CONNECT_TIMEOUT, true)) {
                PeerSession session = new PeerSession(connection, layout, picker, this::addPeers, downloadLimit);
                try {
                    sessions.put(address, session);
                    session.report(picker.done());
                    session.start();
                    serve(session, picker, address);
                } finally {
                    sessions.remove(address);
                    session.close();
                }
            } catch (IOException e) {
                LOG.fine("peer " + address + " failed: " + e.getMessage());
                listener.peerFailed(address, e.getMessage());
            } finally {
                connected.remove(address);
                completePeers.remove(address);
            }
        }
    }

    /**
     * Downloads pieces from one peer until the download is done, or until this peer has nothing
     * we still need, or until it has been useless for {@link #IDLE_LIMIT}.
     */
    private void serve(PeerSession session, PiecePicker picker, InetSocketAddress self) throws IOException {
        long idleSince = System.nanoTime();
        long lastExchange = System.nanoTime() - PEX_INTERVAL.toNanos();
        while (!picker.allDone()) {
            session.report(picker.done());
            if (session.hasEveryPiece()) {
                completePeers.add(self);
            }
            if (System.nanoTime() - lastExchange >= PEX_INTERVAL.toNanos()) {
                session.sharePeers(connected.stream().filter(address -> !address.equals(self)).toList());
                lastExchange = System.nanoTime();
            }
            if (session.isUnchoked()) {
                OptionalInt claimed = picker.claim(session::peerHas);
                if (claimed.isPresent()) {
                    download(session, picker, claimed.getAsInt());
                    idleSince = System.nanoTime();
                    continue;
                }
            }
            // Only give up once the peer has said what it has. Before its bitfield arrives, we
            // cannot tell whether it has anything we want.
            if (session.knowsPieces() && !picker.anyWanted(session::peerHas)) {
                return;
            }
            session.pump(POLL);
            if (System.nanoTime() - idleSince > IDLE_LIMIT.toNanos()) {
                throw new DownloadException("peer gave us nothing useful for " + IDLE_LIMIT.toMinutes() + " minutes");
            }
        }
        try {
            session.report(picker.done());
        } catch (IOException gone) {
            // The download is finished, so a peer that has already hung up has not failed us.
            LOG.fine("could not send the last pieces to " + self + ": " + gone.getMessage());
        }
    }

    /** Downloads one claimed piece. Gives it back to the pool if anything goes wrong. */
    private void download(PeerSession session, PiecePicker picker, int pieceIndex) throws IOException {
        try {
            byte[] piece = session.downloadPiece(pieceIndex, PIECE_TIMEOUT);
            writer.write(pieceIndex, piece);
            ledger.receivedFrom(session.remotePeerId(), piece.length);
        } catch (IOException | RuntimeException e) {
            picker.release(pieceIndex);
            throw e;
        }
        picker.complete(pieceIndex);
        listener.pieceVerified(pieceIndex, picker.doneCount(), layout.pieceCount());
    }

    private static void awaitWorker(Future<?> result) throws IOException {
        try {
            result.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("download interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException("worker failed", e.getCause());
        }
    }
}
