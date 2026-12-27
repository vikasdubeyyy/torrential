package com.vikasdubey.torrential.gui.service;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The port the GUI talks to. An adapter over the real TorrentManager implements it; {@link FakeTorrentService}
 * implements it in memory. Methods may be called from any thread, and subscribers may be called from any thread.
 * Failures are reported as {@link TorrentServiceException}.
 */
public interface TorrentService {

    /** Registers a listener that gets the current snapshot immediately and again after every change. */
    Subscription subscribe(Consumer<Snapshot> listener);

    /** Adds a .torrent file and returns the new torrent's id. */
    String addTorrentFile(Path torrentFile);

    /** Adds a magnet link and returns the new torrent's id. */
    String addMagnet(String magnetUri);

    void pause(String id);

    void resume(String id);

    void remove(String id, boolean deleteFiles);

    Optional<TorrentDetails> details(String id);

    /** Folder new torrents are saved in. */
    Path downloadDirectory();

    /** Changes the folder for torrents added from now on; creates it if missing. */
    void setDownloadDirectory(Path directory);

    BandwidthLimits limits();

    /** The port, connection, queue, seeding and DHT choices. */
    EngineOptions options();

    /** Saves the options. The port and DHT choices apply on the next start; the others at once. */
    void setOptions(EngineOptions options);

    void setLimits(BandwidthLimits limits);

    /** Handle for cancelling a subscription. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }
}
