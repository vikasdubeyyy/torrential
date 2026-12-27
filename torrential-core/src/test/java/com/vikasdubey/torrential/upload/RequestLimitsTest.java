package com.vikasdubey.torrential.upload;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.download.PieceStore;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerLedger;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which block requests the seeder accepts, using the Debian torrent's 256 KiB pieces. */
class RequestLimitsTest {

    @TempDir
    Path tmp;

    @Test
    void blocksUpToOneHundredTwentyEightKibAreServedWhenAligned() throws Exception {
        TorrentSeeder seeder = seeder();
        try {
            assertTrue(seeder.canServe(0, 0, 16 * 1024), "the usual 16 KiB block");
            assertTrue(seeder.canServe(0, 0, 32 * 1024), "a 32 KiB block, which some clients ask for");
            assertTrue(seeder.canServe(0, 16 * 1024, 64 * 1024), "a 64 KiB block starting on a 16 KiB boundary");
            assertTrue(seeder.canServe(0, 0, 128 * 1024), "the largest block allowed");
        } finally {
            seeder.close();
        }
    }

    @Test
    void blocksAreRefusedWhenTheyAreTooLargeOrMisaligned() throws Exception {
        TorrentSeeder seeder = seeder();
        try {
            assertFalse(seeder.canServe(0, 0, 128 * 1024 + 1), "one byte over the limit");
            assertFalse(seeder.canServe(0, 8 * 1024, 16 * 1024), "starts off the 16 KiB boundary");
            assertFalse(seeder.canServe(0, 0, 0), "an empty block");
            assertFalse(seeder.canServe(0, 256 * 1024 - 1024, 2048), "runs past the end of the piece");
        } finally {
            seeder.close();
        }
    }

    private TorrentSeeder seeder() throws Exception {
        Torrent torrent;
        try (InputStream in = getClass().getResourceAsStream("/torrents/debian-13.7.0-amd64-netinst.iso.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        BitSet all = new BitSet();
        all.set(0, torrent.info().pieceCount());
        return new TorrentSeeder(torrent, new PieceStore(FileLayout.of(torrent.info()), tmp),
                new PeerId("-TR0001-808080808080".getBytes(StandardCharsets.US_ASCII)),
                new PeerLedger(), all, Duration.ofSeconds(10));
    }
}
