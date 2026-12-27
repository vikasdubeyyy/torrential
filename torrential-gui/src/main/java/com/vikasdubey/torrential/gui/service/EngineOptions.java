package com.vikasdubey.torrential.gui.service;

/**
 * The engine settings a person can change in the preferences window, apart from folders and speed limits, which have
 * their own methods.
 *
 * @param listenPort TCP port for incoming peers; 0 lets the engine pick one at each start. Applies on next start.
 * @param maxConnectionsPerTorrent how many peers one torrent talks to at once
 * @param maxActiveDownloads how many torrents download at once, the rest wait in the queue; 0 means no limit
 * @param seedAfterDownload keep sharing a torrent once it is complete, instead of pausing it
 * @param enableDht find peers through the DHT as well as trackers. Applies on next start.
 */
public record EngineOptions(int listenPort, int maxConnectionsPerTorrent, int maxActiveDownloads,
                            boolean seedAfterDownload, boolean enableDht) {
    public EngineOptions {
        if (listenPort < 0 || listenPort > 65535) {
            throw new IllegalArgumentException("port must be 0 to 65535: " + listenPort);
        }
        if (maxConnectionsPerTorrent < 1) {
            throw new IllegalArgumentException("connections per torrent must be at least 1");
        }
        if (maxActiveDownloads < 0) {
            throw new IllegalArgumentException("active downloads must not be negative");
        }
    }

    /** True when going from this to {@code other} needs a restart to take effect. */
    public boolean needsRestartFor(EngineOptions other) {
        return listenPort != other.listenPort || enableDht != other.enableDht;
    }
}
