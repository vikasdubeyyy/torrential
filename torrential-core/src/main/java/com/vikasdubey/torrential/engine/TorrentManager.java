package com.vikasdubey.torrential.engine;

import com.vikasdubey.torrential.dht.DhtNode;
import com.vikasdubey.torrential.download.DownloadListener;
import com.vikasdubey.torrential.download.PieceStore;
import com.vikasdubey.torrential.magnet.MagnetLink;
import com.vikasdubey.torrential.magnet.MagnetResolver;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentFile;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.RateLimiter;
import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Holds many torrents at once and runs each on its own threads. This is the engine's front door: a
 * command line or GUI adds torrents, pauses and resumes them, sets speed limits, and reads
 * {@link TorrentStatus} snapshots, either by polling {@link #list} or through an {@link EngineListener}.
 *
 * <p>All torrents share one TCP port and one DHT node, and share the global speed limits. The torrent
 * list and settings are saved under the data directory after every change, so {@link #open} brings
 * the engine back as it was: torrents that were running start again, and each one hashes its files on
 * disk first so it carries on from the pieces it already has.
 *
 * <p>Thread-safe. No method runs a download on the caller's thread. {@link #remove} and {@link #close}
 * wait for the torrent's threads to end, which normally takes well under a second; {@link #pause} does not.
 */
public final class TorrentManager implements Closeable {

    private static final Logger LOG = Logger.getLogger(TorrentManager.class.getName());

    private static final Duration TICK = Duration.ofSeconds(1);
    /** The speed shown is the average of this many ticks, so it does not jump around. */
    private static final int RATE_WINDOW = 5;
    /** How long one peer may take to hand over a magnet link's metadata once connected. */
    private static final Duration METADATA_PEER_TIMEOUT = Duration.ofSeconds(30);
    /** How long a magnet link is searched for before the torrent is marked as failed. Trackers and the DHT are re-asked meanwhile. */
    private static final Duration METADATA_SEARCH_TIME = Duration.ofMinutes(5);
    private static final Duration METADATA_ASK_AGAIN = Duration.ofSeconds(30);
    private static final Duration DHT_WAIT_FOR_TORRENT = Duration.ofSeconds(5);
    private static final Duration STOP_WAIT = Duration.ofSeconds(15);

    private final EngineStore store;
    private final PeerId ourId = PeerId.generate();
    private final PeerListener listener;
    private final CompletableFuture<DhtNode> dht;
    private final RateLimiter globalDownload = new RateLimiter(0);
    private final RateLimiter globalUpload = new RateLimiter(0);
    private final Rate globalDownloadRate = new Rate();
    private final Rate globalUploadRate = new Rate();

    /** Guards {@link #entries} and scheduling. Never taken while holding an entry's monitor. */
    private final Object lock = new Object();
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final List<EngineListener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService events = Executors.newSingleThreadExecutor(daemon("torrential-events"));
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(daemon("torrential-ticker"));

    private volatile EngineSettings settings;
    private volatile Duration chokingRound = com.vikasdubey.torrential.upload.TorrentSeeder.DEFAULT_ROUND;
    private volatile boolean closed;
    private long lastTick = System.nanoTime();

    private TorrentManager(EngineStore store, EngineSettings settings, PeerListener listener) {
        this.store = store;
        this.settings = settings;
        this.listener = listener;
        this.globalDownload.setRate(settings.globalLimits().downloadBytesPerSecond());
        this.globalUpload.setRate(settings.globalLimits().uploadBytesPerSecond());
        this.dht = new CompletableFuture<>();
        if (settings.enableDht()) {
            Thread.startVirtualThread(() -> dht.complete(startDht()));
        } else {
            dht.complete(null);
        }
    }

    /**
     * Opens the engine on a data directory, loading the settings and torrents saved there, and starts
     * every torrent that was not paused. A new directory starts empty with {@code defaultsIfNew}.
     *
     * <p>Listeners added after this returns see only later changes, so call {@link #list} once for
     * the torrents that were loaded.
     *
     * @param dataDir where settings and the torrent list are kept; created if missing
     * @param defaultsIfNew the settings to use when the directory has none saved yet
     * @throws IOException if the data directory cannot be used. A listen port that is already taken is
     *         not an error: the engine falls back to a free port, which {@link #stats} reports.
     */
    public static TorrentManager open(Path dataDir, EngineSettings defaultsIfNew) throws IOException {
        return open(dataDir, defaultsIfNew, com.vikasdubey.torrential.upload.TorrentSeeder.DEFAULT_ROUND);
    }

    /** For tests: a short choking round lets a new peer download without the usual wait for an unchoke. */
    static TorrentManager open(Path dataDir, EngineSettings defaultsIfNew, Duration chokingRound) throws IOException {
        Files.createDirectories(dataDir);
        EngineStore store = new EngineStore(dataDir);
        boolean fresh = !store.hasSettings();
        EngineSettings settings = store.loadSettings(defaultsIfNew);
        if (fresh) {
            store.saveSettings(settings);
        }
        PeerListener listener;
        try {
            listener = new PeerListener(settings.listenPort());
        } catch (java.net.BindException taken) {
            LOG.warning("port " + settings.listenPort() + " is in use; using a free port instead");
            listener = new PeerListener(0);
        }
        TorrentManager manager = new TorrentManager(store, settings, listener);
        manager.chokingRound = chokingRound;
        manager.loadSaved();
        manager.ticker.scheduleAtFixedRate(manager::tick, TICK.toMillis(), TICK.toMillis(), TimeUnit.MILLISECONDS);
        manager.schedule();
        return manager;
    }

    // ---------------------------------------------------------------- adding, removing

    /**
     * Adds a torrent from the bytes of a {@code .torrent} file. It is queued and then started as soon
     * as a download slot is free.
     *
     * @param saveDir where to save the content, or null for {@link EngineSettings#defaultSavePath()}
     * @throws IOException if the bytes are not a valid torrent, or the torrent list cannot be saved
     * @throws DuplicateTorrentException if the torrent is already added
     */
    public TorrentStatus addTorrent(byte[] torrentFile, Path saveDir) throws IOException {
        Torrent torrent;
        try {
            torrent = TorrentParser.parse(torrentFile);
        } catch (RuntimeException invalid) {
            throw new IOException("not a valid torrent: " + invalid.getMessage(), invalid);
        }
        Entry entry = new Entry(torrent.infoHash(), saveDirOrDefault(saveDir), Instant.now(), null);
        entry.setTorrent(torrent);
        return add(entry, torrentFile);
    }

    /**
     * Adds a torrent from a magnet link. It shows as {@link TorrentState#FETCHING_METADATA} until peers
     * deliver the torrent's metadata, and then carries on like any other torrent.
     *
     * @param saveDir where to save the content, or null for {@link EngineSettings#defaultSavePath()}
     * @throws IllegalArgumentException if the text is not a magnet link with an info hash
     * @throws IOException if the torrent list cannot be saved
     * @throws DuplicateTorrentException if the torrent is already added
     */
    public TorrentStatus addMagnet(String magnetUri, Path saveDir) throws IOException {
        MagnetLink link = MagnetLink.parse(magnetUri);
        Entry entry = new Entry(link.infoHash(), saveDirOrDefault(saveDir), Instant.now(), magnetUri);
        entry.displayName = link.displayName();
        return add(entry, null);
    }

    private TorrentStatus add(Entry entry, byte[] torrentFile) throws IOException {
        requireOpen();
        TorrentStatus snapshot;
        synchronized (lock) {
            Entry existing = entries.get(entry.id);
            if (existing != null) {
                throw new DuplicateTorrentException(existing.status());
            }
            if (torrentFile != null) {
                store.saveTorrentFile(entry.id, torrentFile);
            }
            store.saveMeta(entry.id, entry.meta());
            entries.put(entry.id, entry);
            snapshot = entry.status();
        }
        publishAdded(snapshot);
        schedule();
        return snapshot;
    }

    /**
     * Stops a torrent and takes it out of the list. Waits until its threads have ended, so a caller
     * may delete files straight afterwards.
     *
     * @param deleteData also delete the downloaded files (and any folders that become empty)
     * @throws IllegalArgumentException if there is no such torrent
     * @throws IOException if the data cannot be deleted. The torrent is gone from the list anyway.
     */
    public void remove(String id, boolean deleteData) throws IOException {
        requireOpen();
        Entry entry;
        synchronized (lock) {
            entry = require(id);
            entries.remove(id);
        }
        Run run = entry.detachRun();
        entry.setState(TorrentState.PAUSED, null);
        if (run != null) {
            run.stop();
            run.await(STOP_WAIT);
        }
        IOException failure = null;
        try {
            store.delete(id);
        } catch (IOException e) {
            failure = e;
        }
        if (deleteData) {
            Torrent torrent = entry.torrent();
            if (torrent != null) {
                try {
                    new PieceStore(FileLayout.of(torrent.info()), entry.savePath).deleteFiles();
                } catch (IOException e) {
                    failure = e;
                }
            }
        }
        publish(listener -> listener.torrentRemoved(id));
        schedule();
        if (failure != null) {
            throw failure;
        }
    }

    // ---------------------------------------------------------------- pause and resume

    /**
     * Stops a torrent: its peers are disconnected, its announces end (the tracker is told we left), and
     * its seeding stops. The state is {@link TorrentState#PAUSED} at once; the threads wind down in
     * the background. Does nothing if the torrent is already paused.
     *
     * @throws IllegalArgumentException if there is no such torrent
     */
    public void pause(String id) {
        requireOpen();
        Entry entry = get(id);
        Run run = entry.detachRun();
        if (!entry.pause()) {
            return;
        }
        saveMeta(entry);
        if (run != null) {
            Thread.startVirtualThread(run::stop);
        }
        afterChange(entry);
    }

    /**
     * Queues a paused or failed torrent to run again. It starts at once if a download slot is free.
     * Does nothing for a torrent that is already running or queued.
     *
     * @throws IllegalArgumentException if there is no such torrent
     */
    public void resume(String id) {
        requireOpen();
        Entry entry = get(id);
        if (!entry.resume()) {
            return;
        }
        saveMeta(entry);
        afterChange(entry);
    }

    // ---------------------------------------------------------------- reading

    /** A snapshot of every torrent, in the order they were added. */
    public List<TorrentStatus> list() {
        List<Entry> all;
        synchronized (lock) {
            all = new ArrayList<>(entries.values());
        }
        return all.stream().map(Entry::status).toList();
    }

    /** One torrent's peers and trackers, or empty if there is no torrent with that id. */
    public Optional<TorrentDetails> details(String id) {
        Entry entry;
        synchronized (lock) {
            entry = entries.get(id);
        }
        return Optional.ofNullable(entry).map(Entry::details);
    }

    /** A snapshot of one torrent, or empty if there is no torrent with that id. */
    public Optional<TorrentStatus> status(String id) {
        synchronized (lock) {
            return Optional.ofNullable(entries.get(id)).map(Entry::status);
        }
    }

    /** Totals across all torrents, for a status bar. */
    public EngineStats stats() {
        List<Entry> all;
        synchronized (lock) {
            all = new ArrayList<>(entries.values());
        }
        int running = (int) all.stream().filter(e -> e.status().state().isRunning()).count();
        return new EngineStats(globalDownloadRate.value(), globalUploadRate.value(), all.size(), running, listener.port());
    }

    // ---------------------------------------------------------------- limits and settings

    /**
     * Caps one torrent's speed, on top of the global limits. It applies at once. Use
     * {@link Bandwidth#UNLIMITED} to remove the cap.
     *
     * @throws IllegalArgumentException if there is no such torrent
     */
    public void setTorrentLimits(String id, Bandwidth limits) {
        requireOpen();
        Entry entry = get(id);
        entry.setLimits(limits);
        saveMeta(entry);
        afterChange(entry);
    }

    /** The current settings, including the global speed limits. */
    public EngineSettings settings() {
        return settings;
    }

    /**
     * Replaces the settings and saves them. Global speed limits, connection counts, the queue size,
     * and the seeding choice apply right away (the last only to torrents started afterwards). The
     * listen port and the DHT switch apply the next time the manager is opened.
     *
     * @throws IOException if the settings cannot be saved. They are not applied then.
     */
    public void updateSettings(EngineSettings updated) throws IOException {
        requireOpen();
        store.saveSettings(updated);
        this.settings = updated;
        globalDownload.setRate(updated.globalLimits().downloadBytesPerSecond());
        globalUpload.setRate(updated.globalLimits().uploadBytesPerSecond());
        schedule();
    }

    // ---------------------------------------------------------------- listeners

    /** Starts delivering changes to {@code listener}. See {@link EngineListener} for the threading rules. */
    public void addListener(EngineListener listener) {
        listeners.add(listener);
    }

    public void removeListener(EngineListener listener) {
        listeners.remove(listener);
    }

    // ---------------------------------------------------------------- shutdown

    /**
     * Stops every torrent, tells the trackers, closes the port and the DHT, and saves the list. Torrents
     * that were running are running again the next time the manager is opened. Safe to call twice.
     */
    @Override
    public void close() {
        List<Entry> all;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            all = new ArrayList<>(entries.values());
        }
        ticker.shutdownNow();
        List<Run> runs = new ArrayList<>();
        for (Entry entry : all) {
            Run run = entry.detachRun();
            if (run != null) {
                runs.add(run);
            }
        }
        List<Thread> stoppers = runs.stream().map(run -> Thread.startVirtualThread(run::stop)).toList();
        for (Thread stopper : stoppers) {
            joinQuietly(stopper, STOP_WAIT);
        }
        for (Run run : runs) {
            run.await(STOP_WAIT);
        }
        for (Entry entry : all) {
            saveMeta(entry);
        }
        try {
            listener.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "closing the listening port failed", e);
        }
        dht.thenAccept(node -> {
            if (node != null) {
                node.close();
            }
        });
        events.shutdown();
        try {
            events.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- loading and scheduling

    private void loadSaved() throws IOException {
        for (EngineStore.Saved saved : store.loadAll()) {
            try {
                Entry entry = restore(saved);
                entries.put(entry.id, entry);
            } catch (RuntimeException | IOException unusable) {
                LOG.warning("skipping saved torrent " + saved.id() + ": " + unusable.getMessage());
            }
        }
    }

    /** Starts queued torrents while there are download slots free. */
    private void schedule() {
        if (closed) {
            return;
        }
        List<Entry> started = new ArrayList<>();
        synchronized (lock) {
            int limit = settings.maxActiveDownloads();
            int active = 0;
            for (Entry entry : entries.values()) {
                if (entry.usesSlot()) {
                    active++;
                }
            }
            for (Entry entry : entries.values()) {
                if (limit != 0 && active >= limit) {
                    break;
                }
                Run run = entry.startIfQueued();
                if (run != null) {
                    active++;
                    started.add(entry);
                }
            }
        }
        for (Entry entry : started) {
            publishUpdated(entry);
        }
    }

    // ---------------------------------------------------------------- one torrent's thread

    /** One run of one torrent, from queued to paused or failed. */
    private final class Run {
        private final Entry entry;
        private final Thread previous;
        private volatile boolean cancelled;
        private volatile TorrentSession session;
        private Thread thread;

        Run(Entry entry, Thread previous) {
            this.entry = entry;
            this.previous = previous;
        }

        void start() {
            thread = Thread.ofVirtual().name("torrent-" + entry.id.substring(0, 8)).unstarted(this::work);
            entry.lastThread = thread;
            thread.start();
        }

        /** Closes the session, which sends the tracker our goodbye, and then interrupts whatever is still blocked. */
        void stop() {
            cancelled = true;
            TorrentSession current = session;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException e) {
                    LOG.log(Level.FINE, "closing a session failed", e);
                }
            }
            if (thread != null) {
                thread.interrupt();
            }
        }

        void await(Duration limit) {
            if (thread != null) {
                joinQuietly(thread, limit);
                if (thread.isAlive()) {
                    LOG.warning("torrent " + entry.id + " did not stop within " + limit.toSeconds() + " seconds");
                }
            }
        }

        private void work() {
            try {
                if (previous != null) {
                    previous.join();
                }
                if (entry.torrent() == null && !resolveMetadata()) {
                    return;
                }
                runSession();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException failure) {
                if (!cancelled) {
                    LOG.log(Level.FINE, "torrent " + entry.id + " failed", failure);
                    fail(failure);
                }
            }
        }

        /** Fetches a magnet link's metadata and saves it. Returns false if the run ended instead. */
        private boolean resolveMetadata() throws IOException {
            MagnetLink link = MagnetLink.parse(entry.magnet);
            // The DHT is handed over as it is, possibly still starting: trackers and web sources are asked straight away
            // instead of waiting for it, and its lookup begins as soon as it is ready.
            Torrent torrent = MagnetResolver.resolve(link, ourId, listener.port(),
                    new MagnetResolver.Search(METADATA_PEER_TIMEOUT, METADATA_SEARCH_TIME, METADATA_ASK_AGAIN), dht);
            if (cancelled || !entry.adopt(this, torrent)) {
                return false;
            }
            store.saveTorrentFile(entry.id, EngineStore.encode(torrent));
            transition(TorrentState.CHECKING);
            return true;
        }

        private void runSession() throws IOException {
            EngineSettings current = settings;
            boolean seed = current.seedAfterDownload();
            Files.createDirectories(entry.savePath);
            TorrentSession created = new TorrentSession(entry.torrent(), entry.savePath, ourId, 0,
                    current.maxConnectionsPerTorrent(), pieceListener(), dhtOrNull(DHT_WAIT_FOR_TORRENT));
            created.useLimiters(entry.download, entry.upload);
            created.useListener(listener);
            created.chokingRound(chokingRound);
            created.observe(new TorrentSession.Observer() {
                @Override
                public void checked(BitSet verified) {
                    boolean complete = entry.verified(Run.this, verified);
                    if (complete && !seed) {
                        return;
                    }
                    transition(complete ? TorrentState.SEEDING : TorrentState.DOWNLOADING);
                }

                @Override
                public void downloaded() {
                    if (seed) {
                        transition(TorrentState.SEEDING);
                    }
                }
            });
            session = created;
            if (cancelled) {
                created.close();
                return;
            }
            created.run(seed);
            if (!seed && !cancelled && entry.finish(this)) {
                saveMeta(entry);
                afterChange(entry);
            }
        }

        private DownloadListener pieceListener() {
            return new DownloadListener() {
                @Override
                public void pieceVerified(int pieceIndex, int completedPieces, int totalPieces) {
                    entry.pieceVerified(Run.this, pieceIndex);
                }

                @Override
                public void peerFailed(InetSocketAddress peer, String reason) { }
            };
        }

        private void transition(TorrentState state) {
            if (entry.transition(this, state)) {
                afterChange(entry);
            }
        }

        private void fail(Throwable failure) {
            String message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            if (entry.fail(this, message)) {
                afterChange(entry);
            }
        }

        int peers() {
            TorrentSession current = session;
            return current == null ? 0 : current.peerCount();
        }

        TorrentDetails details() {
            TorrentSession current = session;
            return current == null ? new TorrentDetails(List.of(), List.of())
                    : new TorrentDetails(current.peers(), current.trackers());
        }

        int seeds() {
            TorrentSession current = session;
            return current == null ? 0 : current.seedCount();
        }
    }

    // ---------------------------------------------------------------- one torrent's record

    /**
     * Everything the manager knows about one torrent. All mutable fields are guarded by the entry's
     * own monitor, and the monitor is never held while calling out to the manager.
     */
    private final class Entry {
        final String id;
        final Sha1Hash infoHash;
        final Path savePath;
        final Instant addedAt;
        final String magnet;
        final RateLimiter download = new RateLimiter(0, globalDownload);
        final RateLimiter upload = new RateLimiter(0, globalUpload);
        private final Rate downloadRate = new Rate();
        private final Rate uploadRate = new Rate();
        private long lastDownloaded;
        private long lastUploaded;

        String displayName;
        Thread lastThread;
        private Torrent torrent;
        private FileLayout layout;
        private BitSet verifiedPieces = new BitSet();
        private long[] fileDone = new long[0];
        private long bytesDone;
        private TorrentState state = TorrentState.QUEUED;
        private String error;
        private boolean wantRunning = true;
        private Run run;
        private Bandwidth limits = Bandwidth.UNLIMITED;
        private TorrentStatus lastPublished;

        Entry(Sha1Hash infoHash, Path savePath, Instant addedAt, String magnet) {
            this.id = infoHash.hex();
            this.infoHash = infoHash;
            this.savePath = savePath;
            this.addedAt = addedAt;
            this.magnet = magnet;
        }

            synchronized Torrent torrent() {
            return torrent;
        }

        synchronized void setTorrent(Torrent value) {
            this.torrent = value;
            this.layout = FileLayout.of(value.info());
            this.fileDone = new long[value.info().files().size()];
        }

        /**
         * Applies saved state. The saved piece bitmap is only a hint, so that a paused torrent can show
         * its progress without hashing anything; the real check happens when the torrent runs.
         */
        synchronized void restoreState(boolean paused, String pieces, Bandwidth saved) {
            wantRunning = !paused;
            state = paused ? TorrentState.PAUSED : TorrentState.QUEUED;
            setLimits(saved);
            if (torrent != null && pieces != null) {
                try {
                    BitSet bits = BitSet.valueOf(java.util.Base64.getDecoder().decode(pieces));
                    if (bits.length() <= layout.pieceCount()) {
                        applyVerified(bits);
                    }
                } catch (IllegalArgumentException ignored) {
                    // A damaged hint is simply not shown.
                }
            }
        }

        synchronized Properties meta() {
            Properties p = new Properties();
            p.setProperty("savePath", savePath.toString());
            p.setProperty("paused", String.valueOf(!wantRunning));
            p.setProperty("addedAt", String.valueOf(addedAt.toEpochMilli()));
            p.setProperty("maxDownloadBytesPerSecond", String.valueOf(limits.downloadBytesPerSecond()));
            p.setProperty("maxUploadBytesPerSecond", String.valueOf(limits.uploadBytesPerSecond()));
            if (magnet != null) {
                p.setProperty("magnet", magnet);
            }
            if (torrent != null) {
                p.setProperty("pieces", java.util.Base64.getEncoder().encodeToString(verifiedPieces.toByteArray()));
            }
            return p;
        }

        synchronized void setLimits(Bandwidth value) {
            this.limits = value;
            download.setRate(value.downloadBytesPerSecond());
            upload.setRate(value.uploadBytesPerSecond());
        }

        /** Whether this torrent holds one of the download slots. */
        synchronized boolean usesSlot() {
            return state == TorrentState.FETCHING_METADATA || state == TorrentState.CHECKING
                    || state == TorrentState.DOWNLOADING;
        }

        /** If queued, starts it and returns its run. Called with the manager lock held. */
        synchronized Run startIfQueued() {
            if (state != TorrentState.QUEUED || !wantRunning) {
                return null;
            }
            state = torrent == null ? TorrentState.FETCHING_METADATA : TorrentState.CHECKING;
            error = null;
            Run started = new Run(this, lastThread);
            run = started;
            started.start();
            return started;
        }

        /** Detaches the current run, so nothing it does afterwards changes this entry. */
        synchronized Run detachRun() {
            Run old = run;
            run = null;
            return old;
        }

        /** User pause. Returns false if already paused. */
        synchronized boolean pause() {
            if (!wantRunning && state == TorrentState.PAUSED) {
                return false;
            }
            wantRunning = false;
            state = TorrentState.PAUSED;
            error = null;
            clearRates();
            return true;
        }

        synchronized boolean resume() {
            if (wantRunning && state != TorrentState.PAUSED && state != TorrentState.ERROR) {
                return false;
            }
            wantRunning = true;
            state = TorrentState.QUEUED;
            error = null;
            return true;
        }

        synchronized void setState(TorrentState value, String message) {
            this.state = value;
            this.error = message;
        }

        synchronized boolean transition(Run from, TorrentState value) {
            if (run != from) {
                return false;
            }
            state = value;
            return true;
        }

        synchronized boolean fail(Run from, String message) {
            if (run != from) {
                return false;
            }
            run = null;
            state = TorrentState.ERROR;
            error = message;
            clearRates();
            return true;
        }

        /** A download that ends without seeding: nothing left to run, so the torrent is paused. */
        synchronized boolean finish(Run from) {
            if (run != from) {
                return false;
            }
            run = null;
            wantRunning = false;
            state = TorrentState.PAUSED;
            clearRates();
            return true;
        }

        /** Takes the torrent a magnet link resolved to. */
        synchronized boolean adopt(Run from, Torrent resolved) {
            if (run != from) {
                return false;
            }
            setTorrent(resolved);
            return true;
        }

        /** Records which pieces were found on disk. Returns true if that is all of them. */
        synchronized boolean verified(Run from, BitSet found) {
            if (run != from) {
                return false;
            }
            applyVerified(found);
            return found.cardinality() == layout.pieceCount();
        }

        private void applyVerified(BitSet found) {
            verifiedPieces = (BitSet) found.clone();
            java.util.Arrays.fill(fileDone, 0);
            bytesDone = 0;
            for (int i = found.nextSetBit(0); i >= 0; i = found.nextSetBit(i + 1)) {
                count(i);
            }
        }

        synchronized void pieceVerified(Run from, int pieceIndex) {
            if (run == from && !verifiedPieces.get(pieceIndex)) {
                verifiedPieces.set(pieceIndex);
                count(pieceIndex);
            }
        }

        private void count(int pieceIndex) {
            bytesDone += layout.pieceLength(pieceIndex);
            for (FileLayout.Segment segment : layout.pieceSegments(pieceIndex)) {
                fileDone[segment.fileIndex()] += segment.length();
            }
        }

        private void clearRates() {
            downloadRate.clear();
            uploadRate.clear();
        }

        /** Takes one speed sample. Called by the ticker. */
        synchronized void sample(long nanos) {
            long down = download.totalBytes();
            long up = upload.totalBytes();
            downloadRate.add(down - lastDownloaded, nanos);
            uploadRate.add(up - lastUploaded, nanos);
            lastDownloaded = down;
            lastUploaded = up;
        }

        synchronized TorrentDetails details() {
            Run current = run;
            return state.isRunning() && current != null ? current.details() : new TorrentDetails(List.of(), List.of());
        }

        synchronized TorrentStatus status() {
            List<FileProgress> files = new ArrayList<>();
            long total = 0;
            if (torrent != null) {
                total = layout.totalLength();
                for (int i = 0; i < fileDone.length; i++) {
                    TorrentFile file = layout.file(i);
                    files.add(new FileProgress(String.join("/", file.path()), file.length(), fileDone[i]));
                }
            }
            long rate = downloadRate.value();
            Optional<Duration> eta = state == TorrentState.DOWNLOADING && rate > 0
                    ? Optional.of(Duration.ofSeconds((total - bytesDone + rate - 1) / rate))
                    : Optional.empty();
            Run current = run;
            boolean live = state.isRunning() && current != null;
            return new TorrentStatus(id, name(), state, total, bytesDone, files, rate, uploadRate.value(),
                    download.totalBytes(), upload.totalBytes(), live ? current.peers() : 0,
                    live ? current.seeds() : 0, eta, Optional.ofNullable(error), savePath, limits, addedAt);
        }

        private String name() {
            if (torrent != null) {
                return torrent.info().name();
            }
            return displayName != null && !displayName.isBlank() ? displayName : id;
        }

        /** Returns the status if it differs from the last one published, and remembers it. */
        synchronized Optional<TorrentStatus> changedStatus() {
            TorrentStatus now = status();
            if (now.equals(lastPublished)) {
                return Optional.empty();
            }
            lastPublished = now;
            return Optional.of(now);
        }
    }

    // ---------------------------------------------------------------- speed averaging

    /** A speed averaged over the last few samples. */
    private static final class Rate {
        private final long[] bytes = new long[RATE_WINDOW];
        private final long[] nanos = new long[RATE_WINDOW];
        private int next;

        synchronized void add(long sampleBytes, long sampleNanos) {
            bytes[next] = Math.max(0, sampleBytes);
            nanos[next] = sampleNanos;
            next = (next + 1) % RATE_WINDOW;
        }

        synchronized void clear() {
            java.util.Arrays.fill(bytes, 0);
            java.util.Arrays.fill(nanos, 0);
        }

        synchronized long value() {
            long b = 0;
            long n = 0;
            for (int i = 0; i < RATE_WINDOW; i++) {
                b += bytes[i];
                n += nanos[i];
            }
            return n == 0 ? 0 : b * 1_000_000_000L / n;
        }
    }

    // ---------------------------------------------------------------- helpers

    private void tick() {
        try {
            long now = System.nanoTime();
            long elapsed = now - lastTick;
            lastTick = now;
            globalDownloadRate.add(globalDownload.totalBytes() - lastGlobalDown, elapsed);
            globalUploadRate.add(globalUpload.totalBytes() - lastGlobalUp, elapsed);
            lastGlobalDown = globalDownload.totalBytes();
            lastGlobalUp = globalUpload.totalBytes();
            List<Entry> all;
            synchronized (lock) {
                all = new ArrayList<>(entries.values());
            }
            for (Entry entry : all) {
                entry.sample(elapsed);
                publishUpdated(entry);
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "status update failed", e);
        }
    }

    private long lastGlobalDown;
    private long lastGlobalUp;

    private void afterChange(Entry entry) {
        publishUpdated(entry);
        schedule();
    }

    /** Rebuilds an entry from what was saved. Paused torrents stay paused; the others are queued to run. */
    private Entry restore(EngineStore.Saved saved) throws IOException {
        Properties meta = saved.meta();
        Path savePath = Path.of(meta.getProperty("savePath", settings.defaultSavePath().toString()));
        Instant added = Instant.ofEpochMilli(EngineStore.longOf(meta, "addedAt", System.currentTimeMillis()));
        String magnet = meta.getProperty("magnet");
        Entry entry;
        if (saved.torrentFile() != null) {
            Torrent torrent = TorrentParser.parse(saved.torrentFile());
            entry = new Entry(torrent.infoHash(), savePath, added, magnet);
            entry.setTorrent(torrent);
        } else if (magnet != null) {
            MagnetLink link = MagnetLink.parse(magnet);
            entry = new Entry(link.infoHash(), savePath, added, magnet);
            entry.displayName = link.displayName();
        } else {
            throw new IOException("neither a torrent file nor a magnet link was saved");
        }
        if (!entry.id.equals(saved.id())) {
            throw new IOException("saved under the wrong id");
        }
        boolean paused = Boolean.parseBoolean(meta.getProperty("paused", "false"));
        entry.restoreState(paused, meta.getProperty("pieces"),
                new Bandwidth(EngineStore.longOf(meta, "maxDownloadBytesPerSecond", 0),
                        EngineStore.longOf(meta, "maxUploadBytesPerSecond", 0)));
        return entry;
    }

    private DhtNode startDht() {
        DhtNode node = null;
        try {
            node = new DhtNode(listener.port());
            node.start();
            node.bootstrap(DhtNode.defaultBootstrapNodes());
            return node;
        } catch (IOException | RuntimeException e) {
            LOG.warning("DHT unavailable: " + e.getMessage());
            if (node != null) {
                node.close();
            }
            return null;
        }
    }

    /** The DHT node once it has joined, or null if it is off, failed, or is not ready within {@code wait}. */
    private DhtNode dhtOrNull(Duration wait) {
        try {
            return dht.get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return null;
        }
    }

    private Path saveDirOrDefault(Path saveDir) {
        return (saveDir == null ? settings.defaultSavePath() : saveDir).toAbsolutePath().normalize();
    }

    private Entry get(String id) {
        synchronized (lock) {
            return require(id);
        }
    }

    private Entry require(String id) {
        Entry entry = entries.get(id);
        if (entry == null) {
            throw new IllegalArgumentException("no such torrent: " + id);
        }
        return entry;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("the torrent manager is closed");
        }
    }

    private void saveMeta(Entry entry) {
        try {
            store.saveMeta(entry.id, entry.meta());
        } catch (IOException e) {
            LOG.warning("could not save torrent " + entry.id + ": " + e.getMessage());
        }
    }

    private void publishAdded(TorrentStatus status) {
        publish(listener -> listener.torrentAdded(status));
    }

    private void publishUpdated(Entry entry) {
        if (closed) {
            return;
        }
        synchronized (entry) {
            entry.changedStatus().ifPresent(status -> publish(listener -> listener.torrentUpdated(status)));
        }
    }

    private void publish(java.util.function.Consumer<EngineListener> call) {
        try {
            events.execute(() -> {
                for (EngineListener each : listeners) {
                    try {
                        call.accept(each);
                    } catch (RuntimeException e) {
                        LOG.log(Level.WARNING, "an engine listener threw", e);
                    }
                }
            });
        } catch (RejectedExecutionException closedAlready) {
            // The manager is closing, so nobody is listening any more.
        }
    }

    private static void joinQuietly(Thread thread, Duration limit) {
        try {
            thread.join(limit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }
}
