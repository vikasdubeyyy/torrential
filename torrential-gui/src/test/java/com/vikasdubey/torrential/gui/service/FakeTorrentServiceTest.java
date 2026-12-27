package com.vikasdubey.torrential.gui.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FakeTorrentServiceTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=My%20Movie";

    private static TorrentStatus find(FakeTorrentService s, String id) {
        AtomicReference<Snapshot> ref = new AtomicReference<>();
        s.subscribe(ref::set).close();
        return ref.get().torrents().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void magnetStartsInMetadataThenDownloads() {
        FakeTorrentService s = new FakeTorrentService();
        String id = s.addMagnet(MAGNET);
        assertEquals(TorrentState.METADATA, find(s, id).state());
        assertEquals("My Movie", find(s, id).name());
        s.tick(2_500);
        assertEquals(TorrentState.DOWNLOADING, find(s, id).state());
    }

    @Test
    void rejectsBadMagnetAndDuplicates() {
        FakeTorrentService s = new FakeTorrentService();
        assertThrows(TorrentServiceException.class, () -> s.addMagnet("http://example.com"));
        s.addMagnet(MAGNET);
        assertThrows(TorrentServiceException.class, () -> s.addMagnet(MAGNET));
    }

    @Test
    void torrentFileMustExistAndEndInTorrent(@TempDir Path dir) throws Exception {
        FakeTorrentService s = new FakeTorrentService();
        assertThrows(TorrentServiceException.class, () -> s.addTorrentFile(dir.resolve("missing.torrent")));
        Path txt = Files.writeString(dir.resolve("a.txt"), "x");
        assertThrows(TorrentServiceException.class, () -> s.addTorrentFile(txt));
        Path ok = Files.writeString(dir.resolve("linux.torrent"), "x");
        assertEquals("linux", find(s, s.addTorrentFile(ok)).name());
    }

    @Test
    void downloadCompletesAndSeeds(@TempDir Path dir) throws Exception {
        FakeTorrentService s = new FakeTorrentService();
        String id = s.addTorrentFile(Files.writeString(dir.resolve("t.torrent"), "x"));
        for (int i = 0; i < 400; i++) {
            s.tick(1_000);
        }
        TorrentStatus t = find(s, id);
        assertEquals(TorrentState.SEEDING, t.state());
        assertEquals(1.0, t.progress());
        assertEquals(0, t.downRate());
    }

    @Test
    void pauseStopsProgressAndResumeContinues(@TempDir Path dir) throws Exception {
        FakeTorrentService s = new FakeTorrentService();
        String id = s.addTorrentFile(Files.writeString(dir.resolve("t.torrent"), "x"));
        s.tick(1_000);
        s.pause(id);
        double p = find(s, id).progress();
        s.tick(5_000);
        assertEquals(p, find(s, id).progress());
        assertEquals(TorrentState.PAUSED, find(s, id).state());
        s.resume(id);
        s.tick(1_000);
        assertTrue(find(s, id).progress() > p);
    }

    @Test
    void globalDownloadLimitSlowsTorrents(@TempDir Path dir) throws Exception {
        FakeTorrentService s = new FakeTorrentService();
        String id = s.addTorrentFile(Files.writeString(dir.resolve("t.torrent"), "x"));
        s.setLimits(new BandwidthLimits(100 * 1024, 0));
        assertEquals(100 * 1024, find(s, id).downRate());
        assertEquals(new BandwidthLimits(100 * 1024, 0), s.limits());
    }

    @Test
    void subscribersGetCurrentSnapshotAndChanges() {
        FakeTorrentService s = FakeTorrentService.withDemoData();
        int[] calls = {0};
        FakeTorrentService.Subscription sub = s.subscribe(snap -> calls[0]++);
        assertEquals(1, calls[0]);
        s.tick(1_000);
        assertEquals(2, calls[0]);
        sub.close();
        s.tick(1_000);
        assertEquals(2, calls[0]);
    }

    @Test
    void removeDropsTorrentAndUnknownIdFails() {
        FakeTorrentService s = FakeTorrentService.withDemoData();
        s.remove("demo-1", false);
        assertTrue(s.details("demo-1").isEmpty());
        assertThrows(TorrentServiceException.class, () -> s.remove("demo-1", false));
    }
}
