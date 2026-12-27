package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentInfo;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.tracker.AnnounceEvent;
import com.vikasdubey.torrential.tracker.AnnounceRequest;
import com.vikasdubey.torrential.tracker.AnnounceResponse;
import com.vikasdubey.torrential.tracker.HttpTrackerClient;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Downloads the whole Debian netinst ISO (about 790 MB) from the swarm, then re-hashes every
 * piece of the file on disk. Opt-in and long-running, so it needs two things:
 *
 * <ul>
 *   <li>{@code -Dtorrential.network.full=true}, to enable it</li>
 *   <li>{@code -Dtorrential.live.output=<dir>}, a directory with enough free space. The file
 *       is removed afterwards.</li>
 * </ul>
 */
@EnabledIfSystemProperty(named = "torrential.network.full", matches = "true")
class LiveTorrentDownloadTest {

    private static final int MAX_CONNECTIONS = 8;
    private static final int PROGRESS_EVERY = 100;

    @Test
    @Timeout(value = 3, unit = TimeUnit.HOURS)
    void downloadsAndVerifiesTheWholeDebianIso() throws Exception {
        String dir = System.getProperty("torrential.live.output");
        if (dir == null) {
            throw new AssertionError("set -Dtorrential.live.output to a directory with about 1 GB free");
        }
        Path output = Files.createDirectories(Path.of(dir));
        Torrent torrent = Torrents.load(Torrents.DEBIAN);
        Path file = output.resolve(torrent.info().name());

        Progress progress = new Progress(torrent.info().pieceCount());
        try {
            PeerId ourId = PeerId.generate();
            AnnounceResponse announce = new HttpTrackerClient(URI.create(torrent.announce()))
                    .announce(new AnnounceRequest(torrent.infoHash(), ourId, 6881, 0, 0,
                            torrent.info().totalLength(), AnnounceEvent.NONE, 50));
            System.out.println("tracker returned " + announce.peers().size() + " peers");

            new TorrentDownloader(torrent, output, ourId, progress).download(announce.peers(), MAX_CONNECTIONS);

            assertEquals(torrent.info().totalLength(), Files.size(file));
            verifyEveryPieceOnDisk(file, torrent.info());
            System.out.println("verified " + torrent.info().pieceCount() + " pieces on disk");
        } finally {
            progress.printReasons();
            Files.deleteIfExists(file);
        }
    }

    /**
     * Prints progress every {@link #PROGRESS_EVERY} pieces, and tallies why peers were dropped.
     * Numbers in each reason are replaced with N, so reasons that differ only by a port or a
     * piece index count together. Called from worker threads.
     */
    private static final class Progress implements DownloadListener {

        private final int totalPieces;
        private final Map<String, Integer> reasons = new TreeMap<>();
        private int failures;

        Progress(int totalPieces) {
            this.totalPieces = totalPieces;
        }

        @Override
        public synchronized void pieceVerified(int pieceIndex, int completedPieces, int total) {
            if (completedPieces % PROGRESS_EVERY == 0 || completedPieces == totalPieces) {
                System.out.println(LocalTime.now().withNano(0) + "  " + completedPieces + " / " + totalPieces
                        + " pieces, " + failures + " peers dropped so far");
            }
        }

        @Override
        public synchronized void peerFailed(InetSocketAddress peer, String reason) {
            failures++;
            reasons.merge(String.valueOf(reason).replaceAll("\\d+", "N"), 1, Integer::sum);
        }

        synchronized void printReasons() {
            System.out.println("peers dropped: " + failures);
            reasons.forEach((reason, count) -> System.out.println("  " + count + " x " + reason));
        }
    }

    private static void verifyEveryPieceOnDisk(Path file, TorrentInfo info) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            for (int i = 0; i < info.pieceCount(); i++) {
                long offset = (long) i * info.pieceLength();
                int length = (int) Math.min(info.pieceLength(), info.totalLength() - offset);
                byte[] piece = new byte[length];
                in.seek(offset);
                in.readFully(piece);
                assertEquals(info.pieces().get(i), Sha1Hash.of(piece), "piece " + i + " on disk");
            }
        }
    }
}
