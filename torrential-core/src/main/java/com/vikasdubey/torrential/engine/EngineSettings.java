package com.vikasdubey.torrential.engine;

import java.nio.file.Path;

/**
 * Engine-wide settings, saved with the torrent list. Immutable: change them with
 * {@link TorrentManager#updateSettings}, and use the {@code with} methods to derive a new value.
 *
 * @param defaultSavePath where torrents are saved unless the caller names a directory
 * @param listenPort TCP port for incoming peers, shared by every torrent, and the UDP port for the
 *        DHT. 0 picks a free port, which changes on each start, so peers cannot be forwarded to it.
 *        A change takes effect the next time the manager is opened.
 * @param maxConnectionsPerTorrent how many peers one torrent downloads from at once
 * @param maxActiveDownloads how many torrents may check, fetch metadata, or download at once. The
 *        rest wait in {@link TorrentState#QUEUED}. Seeding torrents do not count. 0 means no limit.
 * @param seedAfterDownload keep serving a torrent once it is complete. If false it goes to
 *        {@link TorrentState#PAUSED} instead.
 * @param enableDht look up peers in the DHT, and announce to it, in addition to trackers. Takes
 *        effect the next time the manager is opened.
 * @param globalLimits speed caps shared by all torrents together
 */
public record EngineSettings(
        Path defaultSavePath,
        int listenPort,
        int maxConnectionsPerTorrent,
        int maxActiveDownloads,
        boolean seedAfterDownload,
        boolean enableDht,
        Bandwidth globalLimits) {

    public static final int DEFAULT_PORT = 6881;

    public EngineSettings {
        if (defaultSavePath == null || globalLimits == null) {
            throw new NullPointerException("defaultSavePath and globalLimits are required");
        }
        if (listenPort < 0 || listenPort > 65535) {
            throw new IllegalArgumentException("listenPort must be 0..65535: " + listenPort);
        }
        if (maxConnectionsPerTorrent < 1) {
            throw new IllegalArgumentException("maxConnectionsPerTorrent must be at least 1");
        }
        if (maxActiveDownloads < 0) {
            throw new IllegalArgumentException("maxActiveDownloads must not be negative");
        }
    }

    /** Defaults: port 6881, 8 connections per torrent, 3 active downloads, seed afterwards, DHT on, no caps. */
    public static EngineSettings defaults(Path defaultSavePath) {
        return new EngineSettings(defaultSavePath, DEFAULT_PORT, 8, 3, true, true, Bandwidth.UNLIMITED);
    }

    public EngineSettings withDefaultSavePath(Path value) {
        return new EngineSettings(value, listenPort, maxConnectionsPerTorrent, maxActiveDownloads,
                seedAfterDownload, enableDht, globalLimits);
    }

    public EngineSettings withListenPort(int value) {
        return new EngineSettings(defaultSavePath, value, maxConnectionsPerTorrent, maxActiveDownloads,
                seedAfterDownload, enableDht, globalLimits);
    }

    public EngineSettings withMaxConnectionsPerTorrent(int value) {
        return new EngineSettings(defaultSavePath, listenPort, value, maxActiveDownloads,
                seedAfterDownload, enableDht, globalLimits);
    }

    public EngineSettings withMaxActiveDownloads(int value) {
        return new EngineSettings(defaultSavePath, listenPort, maxConnectionsPerTorrent, value,
                seedAfterDownload, enableDht, globalLimits);
    }

    public EngineSettings withSeedAfterDownload(boolean value) {
        return new EngineSettings(defaultSavePath, listenPort, maxConnectionsPerTorrent, maxActiveDownloads,
                value, enableDht, globalLimits);
    }

    public EngineSettings withEnableDht(boolean value) {
        return new EngineSettings(defaultSavePath, listenPort, maxConnectionsPerTorrent, maxActiveDownloads,
                seedAfterDownload, value, globalLimits);
    }

    public EngineSettings withGlobalLimits(Bandwidth value) {
        return new EngineSettings(defaultSavePath, listenPort, maxConnectionsPerTorrent, maxActiveDownloads,
                seedAfterDownload, enableDht, value);
    }
}
