package com.vikasdubey.torrential.download;

import java.net.InetSocketAddress;

/**
 * Receives progress from {@link TorrentDownloader}. The engine knows nothing about the
 * command line, so a CLI or GUI can report progress through this interface.
 *
 * <p>Methods are called from worker threads, so implementations must be thread-safe.
 */
public interface DownloadListener {

    /** Ignores every event. */
    DownloadListener NONE = new DownloadListener() {
        @Override
        public void pieceVerified(int pieceIndex, int completedPieces, int totalPieces) { }

        @Override
        public void peerFailed(InetSocketAddress peer, String reason) { }
    };

    /** A piece passed its hash check and was written to disk. */
    void pieceVerified(int pieceIndex, int completedPieces, int totalPieces);

    /** A peer was dropped, for example after bad data, a choke, or a dead connection. */
    void peerFailed(InetSocketAddress peer, String reason);
}
