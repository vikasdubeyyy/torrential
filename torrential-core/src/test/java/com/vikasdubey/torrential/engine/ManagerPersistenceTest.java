package com.vikasdubey.torrential.engine;

import static com.vikasdubey.torrential.engine.ManagerFixtures.MULTI;
import static com.vikasdubey.torrential.engine.ManagerFixtures.SINGLE;
import static com.vikasdubey.torrential.engine.ManagerFixtures.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Torrent;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What survives closing the manager and opening it again on the same data directory. */
class ManagerPersistenceTest {

    @TempDir
    Path tmp;

    @Test
    void settingsAndTheTorrentListComeBackAfterARestart() throws Exception {
        Path data = tmp.resolve("data");
        Torrent single = ManagerFixtures.load(SINGLE);
        Torrent multi = ManagerFixtures.load(MULTI);
        String singleId = single.infoHash().hex();
        String multiId = multi.infoHash().hex();
        Path singleDir = tmp.resolve("single");
        Path multiDir = tmp.resolve("multi");
        ManagerFixtures.writeContent(single, singleDir);
        ManagerFixtures.writeContent(multi, multiDir);
        EngineSettings chosen = ManagerFixtures.testSettings(tmp.resolve("downloads"))
                .withMaxActiveDownloads(2).withMaxConnectionsPerTorrent(5).withSeedAfterDownload(true)
                .withGlobalLimits(new Bandwidth(111_000, 222_000));

        try (FakeTracker tracker = new FakeTracker()) {
            TorrentManager first = ManagerFixtures.open(data, tmp.resolve("downloads"));
            first.updateSettings(chosen);
            first.addTorrent(ManagerFixtures.torrentFile(SINGLE, tracker.announceUrl()), singleDir);
            first.addTorrent(ManagerFixtures.torrentFile(MULTI, tracker.announceUrl()), multiDir);
            awaitState(first, singleId, TorrentState.SEEDING);
            awaitState(first, multiId, TorrentState.SEEDING);
            first.setTorrentLimits(singleId, new Bandwidth(1000, 2000));
            first.pause(multiId);
            first.close();

            // Different defaults are offered, but the saved settings must win.
            TorrentManager second = TorrentManager.open(data, ManagerFixtures.testSettings(tmp.resolve("other")),
                    java.time.Duration.ofMillis(100));
            try {
                assertEquals(chosen, second.settings());
                assertEquals(List.of(singleId, multiId), second.list().stream().map(TorrentStatus::id).toList());

                TorrentStatus paused = second.status(multiId).orElseThrow();
                assertEquals(TorrentState.PAUSED, paused.state());
                assertEquals(multiDir.toAbsolutePath().normalize(), paused.savePath());
                assertTrue(paused.isComplete(), "a paused torrent should still show the progress it had");
                assertEquals(40, paused.bytesDone());

                TorrentStatus running = awaitState(second, singleId, TorrentState.SEEDING);
                assertEquals(new Bandwidth(1000, 2000), running.limits());
                assertTrue(running.isComplete());
                assertEquals(TorrentState.PAUSED, second.status(multiId).orElseThrow().state(),
                        "a paused torrent stays paused");
            } finally {
                second.close();
            }
        }
    }

    @Test
    void aFirstRunSavesItsDefaults() throws Exception {
        Path data = tmp.resolve("data");
        EngineSettings defaults = ManagerFixtures.testSettings(tmp.resolve("downloads")).withMaxActiveDownloads(7);

        TorrentManager.open(data, defaults, java.time.Duration.ofMillis(100)).close();

        assertTrue(Files.isRegularFile(data.resolve("settings.properties")));
        TorrentManager again = TorrentManager.open(data, ManagerFixtures.testSettings(tmp.resolve("else")),
                java.time.Duration.ofMillis(100));
        try {
            assertEquals(7, again.settings().maxActiveDownloads());
        } finally {
            again.close();
        }
    }

    @Test
    void aMagnetTorrentIsSavedAsATorrentFileOnceItsMetadataArrives() throws Exception {
        Path data = tmp.resolve("data");
        Torrent single = ManagerFixtures.load(SINGLE);
        String id = single.infoHash().hex();
        Path seedDir = tmp.resolve("seed");
        ManagerFixtures.writeContent(single, seedDir);

        try (FakeTracker tracker = new FakeTracker()) {
            TorrentManager seeder = ManagerFixtures.open(tmp.resolve("seed-data"), seedDir);
            seeder.addTorrent(ManagerFixtures.torrentFile(SINGLE, tracker.announceUrl()), seedDir);
            awaitState(seeder, id, TorrentState.SEEDING);
            int seedPort = seeder.stats().listenPort();
            tracker.setPeers(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), seedPort)));

            TorrentManager first = ManagerFixtures.open(data, tmp.resolve("downloads"));
            first.addMagnet("magnet:?xt=urn:btih:" + id + "&x.pe=127.0.0.1:" + seedPort + "&tr="
                    + java.net.URLEncoder.encode(tracker.announceUrl(), java.nio.charset.StandardCharsets.UTF_8), null);
            awaitState(first, id, TorrentState.SEEDING);
            first.close();
            seeder.close();

            assertTrue(Files.isRegularFile(data.resolve("torrents").resolve(id + ".torrent")));
            TorrentManager second = ManagerFixtures.open(data, tmp.resolve("downloads"));
            try {
                TorrentStatus loaded = second.status(id).orElseThrow();
                assertEquals(single.info().name(), loaded.name(), "the name is known without asking any peer");
                assertEquals(50000, loaded.totalBytes());
                assertEquals(1, loaded.files().size());
            } finally {
                second.close();
            }
        }
    }

    @Test
    void aMagnetThatNeverResolvedIsStillThereAfterARestart() throws Exception {
        Path data = tmp.resolve("data");
        String id = ManagerFixtures.load(SINGLE).infoHash().hex();
        TorrentManager first = ManagerFixtures.open(data, tmp.resolve("downloads"));
        first.addMagnet("magnet:?xt=urn:btih:" + id + "&dn=pending", null);
        first.pause(id);
        first.close();

        TorrentManager second = ManagerFixtures.open(data, tmp.resolve("downloads"));
        try {
            TorrentStatus status = second.status(id).orElseThrow();
            assertEquals("pending", status.name());
            assertEquals(TorrentState.PAUSED, status.state());
            assertEquals(0, status.totalBytes());
        } finally {
            second.close();
        }
    }

    @Test
    void aDamagedEntryIsSkippedAndTheRestOfTheListLoads() throws Exception {
        Path data = tmp.resolve("data");
        Torrent single = ManagerFixtures.load(SINGLE);
        Path dir = tmp.resolve("single");
        ManagerFixtures.writeContent(single, dir);
        try (FakeTracker tracker = new FakeTracker()) {
            TorrentManager first = ManagerFixtures.open(data, tmp.resolve("downloads"));
            first.addTorrent(ManagerFixtures.torrentFile(SINGLE, tracker.announceUrl()), dir);
            first.close();

            Path torrents = data.resolve("torrents");
            Files.writeString(torrents.resolve("1111111111111111111111111111111111111111.properties"), "paused=false\n");
            Files.writeString(torrents.resolve("2222222222222222222222222222222222222222.properties"), "magnet=garbage\n");
            Files.write(torrents.resolve("3333333333333333333333333333333333333333.properties"), new byte[] {1, 2, 3});
            Files.write(torrents.resolve("3333333333333333333333333333333333333333.torrent"), new byte[] {1, 2, 3});

            TorrentManager second = ManagerFixtures.open(data, tmp.resolve("downloads"));
            try {
                assertEquals(List.of(single.infoHash().hex()), second.list().stream().map(TorrentStatus::id).toList());
            } finally {
                second.close();
            }
        }
    }

    @Test
    void removingATorrentRemovesItsSavedFiles() throws Exception {
        Path data = tmp.resolve("data");
        Torrent single = ManagerFixtures.load(SINGLE);
        String id = single.infoHash().hex();
        Path dir = tmp.resolve("single");
        ManagerFixtures.writeContent(single, dir);
        try (FakeTracker tracker = new FakeTracker()) {
            TorrentManager manager = ManagerFixtures.open(data, tmp.resolve("downloads"));
            manager.addTorrent(ManagerFixtures.torrentFile(SINGLE, tracker.announceUrl()), dir);
            assertTrue(Files.exists(data.resolve("torrents").resolve(id + ".torrent")));

            manager.remove(id, false);
            manager.close();

            assertFalse(Files.exists(data.resolve("torrents").resolve(id + ".torrent")));
            assertFalse(Files.exists(data.resolve("torrents").resolve(id + ".properties")));
            TorrentManager again = ManagerFixtures.open(data, tmp.resolve("downloads"));
            try {
                assertTrue(again.list().isEmpty());
            } finally {
                again.close();
            }
        }
    }

    @Test
    void aSavePathThatIsNotWritableIsReportedAsAnErrorNotACrash() throws Exception {
        Path data = tmp.resolve("data");
        Path blocker = Files.writeString(tmp.resolve("a-file"), "not a directory");
        try (FakeTracker tracker = new FakeTracker()) {
            TorrentManager manager = ManagerFixtures.open(data, tmp.resolve("downloads"));
            try {
                String id = ManagerFixtures.load(SINGLE).infoHash().hex();
                manager.addTorrent(ManagerFixtures.torrentFile(SINGLE, tracker.announceUrl()), blocker.resolve("inside"));

                TorrentStatus failed = awaitState(manager, id, TorrentState.ERROR);
                assertTrue(failed.error().isPresent());
            } finally {
                manager.close();
            }
        }
    }
}
