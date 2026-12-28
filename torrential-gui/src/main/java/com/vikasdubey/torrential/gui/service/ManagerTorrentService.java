package com.vikasdubey.torrential.gui.service;

import com.vikasdubey.torrential.engine.Bandwidth;
import com.vikasdubey.torrential.engine.DuplicateTorrentException;
import com.vikasdubey.torrential.engine.EngineListener;
import com.vikasdubey.torrential.engine.EngineStats;
import com.vikasdubey.torrential.engine.TorrentManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * {@link TorrentService} over the real engine. Engine callbacks arrive on the engine's own thread and are passed
 * on as whole snapshots. The engine reports no per-peer or per-tracker data, so those detail lists are empty.
 */
public final class ManagerTorrentService implements TorrentService, AutoCloseable {
    private final TorrentManager manager;

    public ManagerTorrentService(TorrentManager manager) {
        this.manager = manager;
    }

    @Override
    public Subscription subscribe(Consumer<Snapshot> listener) {
        EngineListener bridge = new EngineListener() {
            @Override
            public void torrentAdded(com.vikasdubey.torrential.engine.TorrentStatus status) {
                listener.accept(snapshot());
            }

            @Override
            public void torrentUpdated(com.vikasdubey.torrential.engine.TorrentStatus status) {
                listener.accept(snapshot());
            }

            @Override
            public void torrentRemoved(String id) {
                listener.accept(snapshot());
            }
        };
        manager.addListener(bridge);
        listener.accept(snapshot());
        return () -> manager.removeListener(bridge);
    }

    @Override
    public String addTorrentFile(Path torrentFile) {
        try {
            return manager.addTorrent(Files.readAllBytes(torrentFile), null).id();
        } catch (DuplicateTorrentException e) {
            throw new TorrentServiceException("Already in the list: " + e.existing().name(), e);
        } catch (IOException | RuntimeException e) {
            throw new TorrentServiceException(describe("Could not add " + torrentFile.getFileName(), e), e);
        }
    }

    @Override
    public String addMagnet(String magnetUri) {
        try {
            return manager.addMagnet(magnetUri, null).id();
        } catch (DuplicateTorrentException e) {
            throw new TorrentServiceException("Already in the list: " + e.existing().name(), e);
        } catch (IOException | RuntimeException e) {
            throw new TorrentServiceException(describe("Not a usable magnet link", e), e);
        }
    }

    @Override
    public void pause(String id) {
        guard(() -> manager.pause(id));
    }

    @Override
    public void resume(String id) {
        guard(() -> manager.resume(id));
    }

    @Override
    public void remove(String id, boolean deleteFiles) {
        try {
            manager.remove(id, deleteFiles);
        } catch (IOException | RuntimeException e) {
            throw new TorrentServiceException(describe("Could not remove the torrent", e), e);
        }
    }

    @Override
    public Optional<TorrentDetails> details(String id) {
        return manager.status(id).map(s -> new TorrentDetails(
                s.files().stream().map(f -> new FileStatus(f.path(), f.length(), f.progress())).toList(),
                manager.details(id).stream().flatMap(d -> d.peers().stream())
                        .map(p -> new PeerStatus(p.address(), p.client(), p.progress(), p.downloadRate(), p.uploadRate()))
                        .toList(),
                manager.details(id).stream().flatMap(d -> d.trackers().stream())
                        .map(t -> new TrackerStatus(t.url(), t.status(), t.seeds(), t.peers())).toList(),
                new GeneralInfo(s.id(), s.savePath().toString(), s.addedAt(), s.downloaded(), s.uploaded())));
    }

    @Override
    public Path downloadDirectory() {
        return manager.settings().defaultSavePath();
    }

    @Override
    public void setDownloadDirectory(Path directory) {
        try {
            Files.createDirectories(directory);
            manager.updateSettings(manager.settings().withDefaultSavePath(directory));
        } catch (IOException | RuntimeException e) {
            throw new TorrentServiceException(describe("Could not use that folder", e), e);
        }
    }

    @Override
    public BandwidthLimits limits() {
        Bandwidth b = manager.settings().globalLimits();
        return new BandwidthLimits(b.downloadBytesPerSecond(), b.uploadBytesPerSecond());
    }

    @Override
    public void setLimits(BandwidthLimits limits) {
        try {
            manager.updateSettings(manager.settings().withGlobalLimits(
                    new Bandwidth(limits.maxDownBytesPerSecond(), limits.maxUpBytesPerSecond())));
        } catch (IOException | RuntimeException e) {
            throw new TorrentServiceException(describe("Could not save the limits", e), e);
        }
    }

    @Override
    public EngineOptions options() {
        com.vikasdubey.torrential.engine.EngineSettings e = manager.settings();
        return new EngineOptions(e.listenPort(), e.maxConnectionsPerTorrent(), e.maxActiveDownloads(),
                e.seedAfterDownload(), e.enableDht());
    }

    @Override
    public void setOptions(EngineOptions options) {
        try {
            manager.updateSettings(manager.settings()
                    .withListenPort(options.listenPort())
                    .withMaxConnectionsPerTorrent(options.maxConnectionsPerTorrent())
                    .withMaxActiveDownloads(options.maxActiveDownloads())
                    .withSeedAfterDownload(options.seedAfterDownload())
                    .withEnableDht(options.enableDht()));
        } catch (IOException | RuntimeException e) {
            throw new TorrentServiceException(describe("Could not save the settings", e), e);
        }
    }

    /** The engine's TCP listen port, which differs from the setting when that port was taken. */
    public int listenPort() {
        return manager.stats().listenPort();
    }

    @Override
    public void close() {
        manager.close();
    }

    private Snapshot snapshot() {
        EngineStats stats = manager.stats();
        return new Snapshot(manager.list().stream().map(ManagerTorrentService::convert).toList(),
                new GlobalStatus(stats.downloadRate(), stats.uploadRate()));
    }

    static TorrentStatus convert(com.vikasdubey.torrential.engine.TorrentStatus s) {
        long eta = s.eta().map(Duration::toSeconds).orElse(-1L);
        double progress = Math.max(0, Math.min(1, s.progress()));
        return new TorrentStatus(s.id(), s.name(), s.totalBytes(), progress, convert(s.state()), s.downloadRate(),
                s.uploadRate(), s.peers(), s.seeds(), eta, s.error().orElse(null));
    }

    static TorrentState convert(com.vikasdubey.torrential.engine.TorrentState s) {
        return switch (s) {
            case QUEUED -> TorrentState.QUEUED;
            case FETCHING_METADATA -> TorrentState.METADATA;
            case CHECKING -> TorrentState.CHECKING;
            case DOWNLOADING -> TorrentState.DOWNLOADING;
            case SEEDING -> TorrentState.SEEDING;
            case PAUSED -> TorrentState.PAUSED;
            case ERROR -> TorrentState.ERROR;
        };
    }

    private static void guard(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            throw new TorrentServiceException(describe("The engine refused the request", e), e);
        }
    }

    private static String describe(String what, Exception e) {
        return e.getMessage() == null ? what : what + ": " + e.getMessage();
    }
}
