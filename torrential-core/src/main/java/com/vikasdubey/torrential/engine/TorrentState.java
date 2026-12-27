package com.vikasdubey.torrential.engine;

/** Where a managed torrent is in its life. A UI maps these to icons and filters. */
public enum TorrentState {
    /** Waiting for a free download slot (see {@link EngineSettings#maxActiveDownloads()}). */
    QUEUED,
    /** Added from a magnet link; the torrent's metadata is still being fetched from peers. */
    FETCHING_METADATA,
    /** Hashing the files already on disk to find out which pieces we have. */
    CHECKING,
    DOWNLOADING,
    /** Complete, and serving pieces to peers. */
    SEEDING,
    /**
     * Stopped by the user, or finished with {@link EngineSettings#seedAfterDownload()} off. Nothing
     * runs and no port is used for it.
     */
    PAUSED,
    /** Stopped by a failure; {@link TorrentStatus#error()} says why. Resuming tries again. */
    ERROR;

    /** True while the torrent has threads or sockets open. */
    public boolean isRunning() {
        return this == FETCHING_METADATA || this == CHECKING || this == DOWNLOADING || this == SEEDING;
    }
}
