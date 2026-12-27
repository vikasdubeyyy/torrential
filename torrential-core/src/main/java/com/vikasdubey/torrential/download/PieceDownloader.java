package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.RateLimiter;
import java.io.IOException;
import java.time.Duration;
import java.util.BitSet;

/**
 * Downloads one piece from one already-connected peer. The engine uses {@link TorrentDownloader}
 * instead; this is for fetching a single piece.
 */
public final class PieceDownloader {

    private PieceDownloader() {}

    /**
     * Sends {@code interested}, waits until the peer has the piece and has unchoked us, then
     * downloads and verifies it.
     *
     * @param timeout the whole operation must finish within this time
     * @return the piece bytes, already checked against the torrent's hash
     * @throws DownloadException if the peer chokes us, does not have the piece, sends bad data,
     *         or runs past the timeout
     * @throws IOException on a network error
     */
    public static byte[] download(PeerConnection peer, FileLayout layout, int pieceIndex, Duration timeout)
            throws IOException {
        PeerSession session = new PeerSession(peer, layout, new PiecePicker(layout.pieceCount(), new BitSet()),
                learned -> { }, RateLimiter.UNLIMITED);
        session.start();

        long deadline = System.nanoTime() + timeout.toNanos();
        while (!session.canRequest(pieceIndex)) {
            session.pump(PeerSession.untilDeadline(deadline));
        }
        return session.downloadPiece(pieceIndex, PeerSession.untilDeadline(deadline));
    }
}
