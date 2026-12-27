package com.vikasdubey.torrential.gui.service;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-memory {@link TorrentService} that simulates downloads, so every screen works without the engine.
 * Time only moves when {@link #tick(long)} is called, which keeps tests deterministic.
 */
public final class FakeTorrentService implements TorrentService {
    private static final long MIB = 1024 * 1024;
    private static final long METADATA_MILLIS = 2_000;
    private static final Pattern BTIH = Pattern.compile("xt=urn:btih:([0-9a-zA-Z]{32,40})");
    private static final Pattern DISPLAY_NAME = Pattern.compile("[?&]dn=([^&]*)");

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();
    private BandwidthLimits limits = BandwidthLimits.UNLIMITED;
    private EngineOptions options = new EngineOptions(6881, 8, 3, true, true);
    private int nextFile = 1;
    private Path downloadDirectory = Path.of(System.getProperty("user.home"), "Downloads");

    /** A service pre-loaded with a few torrents in different states. */
    public static FakeTorrentService withDemoData() {
        FakeTorrentService s = new FakeTorrentService();
        s.addEntry("demo-1", "ubuntu-24.04-desktop-amd64.iso", 3 * 1024 * MIB, 0.42, TorrentState.DOWNLOADING, 1_800_000L, 1);
        s.addEntry("demo-2", "Big Buck Bunny (2008)", 850 * MIB, 0.08, TorrentState.DOWNLOADING, 600_000L, 3);
        s.addEntry("demo-3", "linux-docs-archive", 120 * MIB, 1.0, TorrentState.SEEDING, 400_000L, 2);
        s.addEntry("demo-4", "public-domain-books", 2_400 * MIB, 0.67, TorrentState.PAUSED, 900_000L, 4);
        s.publish();
        return s;
    }

    private static final class Entry {
        final String id;
        final String name;
        final long total;
        final long baseRate;
        final int fileCount;
        double progress;
        TorrentState state;
        TorrentState stateBeforePause = TorrentState.DOWNLOADING;
        long metadataLeft;
        String error;

        Entry(String id, String name, long total, double progress, TorrentState state, long baseRate, int fileCount) {
            this.id = id;
            this.name = name;
            this.total = total;
            this.progress = progress;
            this.state = state;
            this.baseRate = baseRate;
            this.fileCount = fileCount;
        }
    }

    private synchronized void addEntry(String id, String name, long total, double progress, TorrentState state,
                                       long baseRate, int fileCount) {
        entries.put(id, new Entry(id, name, total, progress, state, baseRate, fileCount));
    }

    @Override
    public Subscription subscribe(Consumer<Snapshot> listener) {
        listeners.add(listener);
        listener.accept(snapshot());
        return () -> listeners.remove(listener);
    }

    @Override
    public String addTorrentFile(Path torrentFile) {
        if (!Files.isRegularFile(torrentFile)) {
            throw new TorrentServiceException("Not a file: " + torrentFile);
        }
        String file = torrentFile.getFileName().toString();
        if (!file.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
            throw new TorrentServiceException("Not a .torrent file: " + file);
        }
        String id;
        synchronized (this) {
            id = "file-" + nextFile++;
            addEntry(id, file.substring(0, file.length() - ".torrent".length()), 300 * MIB, 0,
                    TorrentState.DOWNLOADING, 1_000_000L, 3);
        }
        publish();
        return id;
    }

    @Override
    public String addMagnet(String magnetUri) {
        Matcher m = BTIH.matcher(magnetUri);
        if (!magnetUri.startsWith("magnet:?") || !m.find()) {
            throw new TorrentServiceException("Not a valid magnet link");
        }
        String id = m.group(1).toLowerCase(Locale.ROOT);
        String name = id;
        Matcher dn = DISPLAY_NAME.matcher(magnetUri);
        if (dn.find()) {
            name = URLDecoder.decode(dn.group(1), StandardCharsets.UTF_8);
        }
        synchronized (this) {
            if (entries.containsKey(id)) {
                throw new TorrentServiceException("That torrent is already in the list");
            }
            addEntry(id, name, 700 * MIB, 0, TorrentState.METADATA, 1_200_000L, 1);
            entries.get(id).metadataLeft = METADATA_MILLIS;
        }
        publish();
        return id;
    }

    @Override
    public void pause(String id) {
        synchronized (this) {
            Entry e = require(id);
            if (e.state.active()) {
                e.stateBeforePause = e.state;
                e.state = TorrentState.PAUSED;
            }
        }
        publish();
    }

    @Override
    public void resume(String id) {
        synchronized (this) {
            Entry e = require(id);
            if (e.state == TorrentState.PAUSED) {
                e.state = e.progress >= 1 ? TorrentState.SEEDING
                        : e.stateBeforePause == TorrentState.METADATA ? TorrentState.METADATA : TorrentState.DOWNLOADING;
            } else if (e.state == TorrentState.ERROR) {
                e.error = null;
                e.state = TorrentState.DOWNLOADING;
            }
        }
        publish();
    }

    @Override
    public void remove(String id, boolean deleteFiles) {
        synchronized (this) {
            require(id);
            entries.remove(id);
        }
        publish();
    }

    @Override
    public synchronized Optional<TorrentDetails> details(String id) {
        Entry e = entries.get(id);
        if (e == null) {
            return Optional.empty();
        }
        List<FileStatus> files = new ArrayList<>();
        if (e.state != TorrentState.METADATA) {
            long each = e.total / e.fileCount;
            for (int i = 0; i < e.fileCount; i++) {
                // Files complete in order, like a sequential download would.
                double p = Math.max(0, Math.min(1, e.progress * e.fileCount - i));
                files.add(new FileStatus(e.name + "/part-" + (i + 1) + ".dat", each, p));
            }
        }
        List<PeerStatus> peers = new ArrayList<>();
        int n = peerCount(e);
        for (int i = 0; i < n; i++) {
            long down = e.state == TorrentState.DOWNLOADING ? currentDownRate(e) / n : 0;
            long up = currentUpRate(e) / n;
            peers.add(new PeerStatus("203.0.113." + (10 + i) + ":" + (51000 + i),
                    i % 2 == 0 ? "qBittorrent 4.6" : "Transmission 4.0", Math.min(1.0, 0.3 + 0.2 * i), down, up));
        }
        String trackerStatus = e.state == TorrentState.PAUSED ? "Stopped" : "Working";
        List<TrackerStatus> trackers = List.of(
                new TrackerStatus("udp://tracker.example.org:6969/announce", trackerStatus, 12, 40),
                new TrackerStatus("https://tracker2.example.net/announce", "Not contacted yet", -1, -1));
        long downloaded = (long) (e.total * e.progress);
        GeneralInfo general = new GeneralInfo(e.id, downloadDirectory.toString(),
                java.time.Instant.parse("2026-10-27T03:00:00Z"), downloaded, downloaded / 3);
        return Optional.of(new TorrentDetails(files, peers, trackers, general));
    }

    @Override
    public synchronized Path downloadDirectory() {
        return downloadDirectory;
    }

    @Override
    public synchronized void setDownloadDirectory(Path directory) {
        this.downloadDirectory = directory;
    }

    @Override
    public synchronized BandwidthLimits limits() {
        return limits;
    }

    @Override
    public synchronized EngineOptions options() {
        return options;
    }

    @Override
    public synchronized void setOptions(EngineOptions newOptions) {
        this.options = newOptions;
    }

    @Override
    public void setLimits(BandwidthLimits newLimits) {
        synchronized (this) {
            this.limits = newLimits;
        }
        publish();
    }

    /** Moves simulated time forward and publishes a new snapshot. */
    public void tick(long millis) {
        synchronized (this) {
            int downloading = downloadingCount();
            for (Entry e : entries.values()) {
                switch (e.state) {
                    case METADATA -> {
                        e.metadataLeft -= millis;
                        if (e.metadataLeft <= 0) {
                            e.state = TorrentState.DOWNLOADING;
                        }
                    }
                    case DOWNLOADING -> {
                        long rate = rateFor(e, downloading);
                        e.progress = Math.min(1.0, e.progress + (double) rate * millis / 1000 / e.total);
                        if (e.progress >= 1.0) {
                            e.state = TorrentState.SEEDING;
                        }
                    }
                    default -> { }
                }
            }
        }
        publish();
    }

    private int downloadingCount() {
        return (int) entries.values().stream().filter(x -> x.state == TorrentState.DOWNLOADING).count();
    }

    private long rateFor(Entry e, int downloading) {
        long rate = e.baseRate;
        if (limits.maxDownBytesPerSecond() > 0 && downloading > 0) {
            rate = Math.min(rate, limits.maxDownBytesPerSecond() / downloading);
        }
        return rate;
    }

    private long currentDownRate(Entry e) {
        return rateFor(e, downloadingCount());
    }

    private long currentUpRate(Entry e) {
        if (e.state != TorrentState.SEEDING && e.state != TorrentState.DOWNLOADING) {
            return 0;
        }
        long rate = e.baseRate / 4;
        if (limits.maxUpBytesPerSecond() > 0) {
            rate = Math.min(rate, limits.maxUpBytesPerSecond());
        }
        return rate;
    }

    private static int peerCount(Entry e) {
        return switch (e.state) {
            case DOWNLOADING -> 3 + e.fileCount;
            case SEEDING -> 2;
            default -> 0;
        };
    }

    private Entry require(String id) {
        Entry e = entries.get(id);
        if (e == null) {
            throw new TorrentServiceException("No such torrent: " + id);
        }
        return e;
    }

    private synchronized Snapshot snapshot() {
        List<TorrentStatus> list = new ArrayList<>();
        long down = 0;
        long up = 0;
        for (Entry e : entries.values()) {
            long d = e.state == TorrentState.DOWNLOADING ? currentDownRate(e) : 0;
            long u = currentUpRate(e);
            down += d;
            up += u;
            long eta = d > 0 ? (long) Math.ceil((1 - e.progress) * e.total / d) : -1;
            int peers = peerCount(e);
            list.add(new TorrentStatus(e.id, e.name, e.total, e.progress, e.state, d, u, peers,
                    e.state == TorrentState.SEEDING ? 0 : Math.min(peers, 2), eta, e.error));
        }
        return new Snapshot(list, new GlobalStatus(down, up));
    }

    private void publish() {
        Snapshot s = snapshot();
        for (Consumer<Snapshot> l : listeners) {
            l.accept(s);
        }
    }
}
