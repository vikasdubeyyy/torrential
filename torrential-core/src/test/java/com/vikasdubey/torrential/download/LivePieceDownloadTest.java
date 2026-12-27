package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.tracker.AnnounceEvent;
import com.vikasdubey.torrential.tracker.AnnounceRequest;
import com.vikasdubey.torrential.tracker.AnnounceResponse;
import com.vikasdubey.torrential.tracker.HttpTrackerClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Downloads piece 0 of the Debian netinst ISO from real peers, verifies it, and writes it to disk.
 * Opt-in: run with {@code mvn test -Dtorrential.network=true}. This is one legal 256 KiB piece
 * of a public ISO, not the whole image.
 */
@EnabledIfSystemProperty(named = "torrential.network", matches = "true")
class LivePieceDownloadTest {

    private static final int MAX_ATTEMPTS = 10;

    @TempDir
    Path tmp;

    @Test
    void downloadsVerifiesAndWritesPieceZero() throws Exception {
        Torrent torrent = Torrents.load(Torrents.DEBIAN);
        FileLayout layout = FileLayout.of(torrent.info());
        PeerId ourId = PeerId.generate();

        AnnounceResponse announce = new HttpTrackerClient(URI.create(torrent.announce()))
                .announce(new AnnounceRequest(torrent.infoHash(), ourId, 6881, 0, 0, torrent.info().totalLength(),
                        AnnounceEvent.NONE, 50));

        byte[] piece = null;
        int attempts = 0;
        for (InetSocketAddress address : announce.peers()) {
            if (attempts == MAX_ATTEMPTS) {
                break;
            }
            attempts++;
            try (PeerConnection peer = PeerConnection.open(address, torrent.infoHash(), ourId, Duration.ofSeconds(5))) {
                piece = PieceDownloader.download(peer, layout, 0, Duration.ofSeconds(30));
                break;
            } catch (IOException e) {
                // Choked, slow, or refusing peers are common in a swarm. Try the next one.
            }
        }
        if (piece == null) {
            throw new AssertionError("no peer delivered piece 0 in " + attempts + " attempts");
        }

        // PieceDownloader has already checked the hash. Write the piece and confirm the file on disk.
        new PieceStore(layout, tmp).write(0, piece);
        Path file = tmp.resolve(torrent.info().name());
        assertEquals(layout.pieceLength(0), Files.size(file));
    }
}
