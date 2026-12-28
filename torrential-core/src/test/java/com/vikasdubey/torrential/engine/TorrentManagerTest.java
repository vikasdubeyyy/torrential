package com.vikasdubey.torrential.engine;

import static com.vikasdubey.torrential.engine.ManagerFixtures.MULTI;
import static com.vikasdubey.torrential.engine.ManagerFixtures.SINGLE;
import static com.vikasdubey.torrential.engine.ManagerFixtures.await;
import static com.vikasdubey.torrential.engine.ManagerFixtures.awaitState;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.Handshake;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.peer.PeerMessage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The manager's lifecycle, run against a fake tracker and, for transfers, a second manager as the seed. */
class TorrentManagerTest {

    @TempDir
    Path tmp;

    private FakeTracker tracker;
    private TorrentManager seeder;
    private TorrentManager manager;
    private Torrent single;
    private byte[] singleFile;
    private String singleId;

    @BeforeEach
    void setUp() throws IOException {
        tracker = new FakeTracker();
        single = ManagerFixtures.load(SINGLE);
        singleId = single.infoHash().hex();
        singleFile = ManagerFixtures.torrentFile(SINGLE, tracker.announceUrl());
        manager = ManagerFixtures.open(tmp.resolve("data-a"), tmp.resolve("down-a"));
    }

    @AfterEach
    void tearDown() {
        manager.close();
        if (seeder != null) {
            seeder.close();
        }
        tracker.close();
    }

    /** A second manager that already has the single-file fixture and seeds it, announced through the tracker. */
    private void startSeeder() throws IOException, InterruptedException {
        Path seedDir = tmp.resolve("seed-content");
        ManagerFixtures.writeContent(single, seedDir);
        seeder = ManagerFixtures.open(tmp.resolve("data-seed"), seedDir);
        seeder.addTorrent(singleFile, seedDir);
        awaitState(seeder, singleId, TorrentState.SEEDING);
        tracker.setPeers(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), seeder.stats().listenPort())));
    }

    @Test
    void aTorrentWhoseDataIsOnDiskGoesStraightToSeedingWithFullProgress() throws Exception {
        Path dir = tmp.resolve("complete");
        ManagerFixtures.writeContent(single, dir);

        TorrentStatus added = manager.addTorrent(singleFile, dir);
        assertEquals(singleId, added.id());
        assertEquals(single.info().name(), added.name());

        TorrentStatus seeding = awaitState(manager, singleId, TorrentState.SEEDING);
        assertTrue(seeding.isComplete());
        assertEquals(1.0, seeding.progress());
        assertEquals(50000, seeding.totalBytes());
        assertEquals(1, seeding.files().size());
        assertEquals(50000, seeding.files().get(0).bytesDone());
        assertEquals(1.0, seeding.files().get(0).progress());
        assertEquals(dir.toAbsolutePath().normalize(), seeding.savePath());
        assertTrue(seeding.error().isEmpty());
        assertTrue(seeding.eta().isEmpty());
        assertEquals(List.of(seeding), manager.list());
        awaitAnnounce("started");
        assertTrue(tracker.events().contains("started"), tracker.events().toString());
    }

    @Test
    void addingTheSameTorrentTwiceIsRejectedAndABadTorrentIsAnIOException() throws Exception {
        manager.addTorrent(singleFile, tmp.resolve("one"));

        DuplicateTorrentException duplicate = assertThrows(DuplicateTorrentException.class,
                () -> manager.addTorrent(singleFile, tmp.resolve("two")));
        assertEquals(singleId, duplicate.existing().id());
        assertEquals(1, manager.list().size());

        assertThrows(IOException.class, () -> manager.addTorrent("not a torrent".getBytes(), null));
        assertThrows(IllegalArgumentException.class, () -> manager.addMagnet("http://example.com", null));
        assertThrows(IllegalArgumentException.class, () -> manager.pause("0000"));
        assertThrows(IllegalArgumentException.class, () -> manager.remove("0000", false));
        assertTrue(manager.status("0000").isEmpty());
    }

    @Test
    void listenersHearAboutAddedUpdatedAndRemovedTorrents() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        manager.addListener(new EngineListener() {
            @Override
            public void torrentAdded(TorrentStatus status) {
                seen.add("added " + status.id());
            }

            @Override
            public void torrentUpdated(TorrentStatus status) {
                seen.add("updated " + status.state());
            }

            @Override
            public void torrentRemoved(String id) {
                seen.add("removed " + id);
            }
        });
        Path dir = tmp.resolve("complete");
        ManagerFixtures.writeContent(single, dir);

        manager.addTorrent(singleFile, dir);
        awaitState(manager, singleId, TorrentState.SEEDING);
        manager.remove(singleId, false);
        manager.close();

        assertEquals("added " + singleId, seen.get(0));
        assertTrue(seen.contains("updated SEEDING"), seen.toString());
        assertEquals("removed " + singleId, seen.get(seen.size() - 1));
    }

    @Test
    void aTorrentIsDownloadedFromAnotherManagerAndThenSeeds() throws Exception {
        startSeeder();
        Path dir = tmp.resolve("download");
        manager.addTorrent(singleFile, dir);

        TorrentStatus done = await(manager, singleId, s -> s.state() == TorrentState.SEEDING);

        assertArrayEquals(ManagerFixtures.payload(50000), Files.readAllBytes(dir.resolve(single.info().name())));
        assertTrue(done.isComplete());
        assertEquals(50000, done.files().get(0).bytesDone());
        assertTrue(done.downloaded() >= 50000, "downloaded " + done.downloaded());
        awaitAnnounce("completed");
        assertTrue(tracker.events().contains("completed"), tracker.events().toString());
        TorrentStatus uploading = await(seeder, singleId, s -> s.uploaded() >= 50000);
        assertEquals(TorrentState.SEEDING, uploading.state());
    }

    @Test
    void aSeedingTorrentReportsItsTrackerAndTheDownloaderAsAPeer() throws Exception {
        Path dir = tmp.resolve("complete");
        ManagerFixtures.writeContent(single, dir);
        manager.addTorrent(singleFile, dir);
        awaitState(manager, singleId, TorrentState.SEEDING);
        awaitAnnounce("started");

        TorrentDetails details = awaitDetails(d -> d.trackers().stream().anyMatch(t -> t.status().equals("Working")));
        assertEquals(tracker.announceUrl(), details.trackers().get(0).url());
        assertTrue(details.peers().isEmpty());

        try (PeerConnection peer = PeerConnection.open(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), manager.stats().listenPort()),
                single.infoHash(), PeerId.generate(), java.time.Duration.ofSeconds(5))) {
            peer.send(new PeerMessage.Bitfield(new byte[] {(byte) 0x80}));
            PeerInfo seen = awaitDetails(d -> d.peers().size() == 1 && d.peers().get(0).progress() > 0)
                    .peers().get(0);
            assertEquals("TR 0001", seen.client());
            assertTrue(seen.address().contains(":"), seen.address());
        }

        manager.pause(singleId);
        TorrentDetails paused = manager.details(singleId).orElseThrow();
        assertTrue(paused.peers().isEmpty());
        assertTrue(paused.trackers().isEmpty());
        assertTrue(manager.details("unknown").isEmpty());
    }

    private TorrentDetails awaitDetails(java.util.function.Predicate<TorrentDetails> condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        TorrentDetails last = manager.details(singleId).orElseThrow();
        while (!condition.test(last) && System.nanoTime() < deadline) {
            Thread.sleep(20);
            last = manager.details(singleId).orElseThrow();
        }
        assertTrue(condition.test(last), last.toString());
        return last;
    }

    @Test
    void aMultiFileTorrentReportsProgressPerFile() throws Exception {
        Torrent multi = ManagerFixtures.load(MULTI);
        Path dir = tmp.resolve("multi");
        ManagerFixtures.writeContent(multi, dir);

        manager.addTorrent(ManagerFixtures.torrentFile(MULTI, tracker.announceUrl()), dir);
        TorrentStatus seeding = awaitState(manager, multi.infoHash().hex(), TorrentState.SEEDING);

        assertEquals(multi.info().files().size(), seeding.files().size());
        assertEquals(40, seeding.totalBytes());
        for (int i = 0; i < seeding.files().size(); i++) {
            FileProgress file = seeding.files().get(i);
            assertEquals(multi.info().files().get(i).length(), file.length());
            assertEquals(file.length(), file.bytesDone(), file.path());
            assertEquals(1.0, file.progress());
        }
        assertEquals(String.join("/", multi.info().files().get(0).path()), seeding.files().get(0).path());
    }

    @Test
    void pausingStopsSeedingAndTheTrackerIsToldWeLeft() throws Exception {
        Path dir = tmp.resolve("complete");
        ManagerFixtures.writeContent(single, dir);
        manager.addTorrent(singleFile, dir);
        awaitState(manager, singleId, TorrentState.SEEDING);
        awaitAnnounce("started");
        int port = manager.stats().listenPort();
        assertTrue(handshakeIsAnswered(port), "a seeding torrent should answer a handshake");

        manager.pause(singleId);

        assertEquals(TorrentState.PAUSED, manager.status(singleId).orElseThrow().state());
        awaitAnnounce("stopped");
        assertTrue(tracker.events().contains("stopped"), tracker.events().toString());
        assertFalse(handshakeIsAnswered(port), "a paused torrent must not answer peers");
        assertEquals(0, manager.status(singleId).orElseThrow().peers());
        assertEquals(0, manager.stats().running());

        manager.resume(singleId);
        awaitState(manager, singleId, TorrentState.SEEDING);
        assertTrue(handshakeIsAnswered(port), "a resumed torrent should answer again");
    }

    @Test
    void removingKeepsTheFilesUnlessToldToDeleteThem() throws Exception {
        Path keep = tmp.resolve("keep");
        ManagerFixtures.writeContent(single, keep);
        manager.addTorrent(singleFile, keep);
        awaitState(manager, singleId, TorrentState.SEEDING);
        manager.remove(singleId, false);
        assertTrue(manager.list().isEmpty());
        assertTrue(Files.exists(keep.resolve(single.info().name())));

        Torrent multi = ManagerFixtures.load(MULTI);
        Path gone = tmp.resolve("gone");
        ManagerFixtures.writeContent(multi, gone);
        Files.writeString(gone.resolve("unrelated.txt"), "mine");
        String multiId = multi.infoHash().hex();
        manager.addTorrent(ManagerFixtures.torrentFile(MULTI, tracker.announceUrl()), gone);
        awaitState(manager, multiId, TorrentState.SEEDING);

        manager.remove(multiId, true);

        assertTrue(manager.status(multiId).isEmpty());
        for (var file : multi.info().files()) {
            Path target = gone;
            for (String part : file.path()) {
                target = target.resolve(part);
            }
            assertFalse(Files.exists(target), target.toString());
        }
        assertTrue(Files.exists(gone.resolve("unrelated.txt")), "files the torrent does not own are left alone");
        assertFalse(Files.exists(gone.resolve(multi.info().files().get(0).path().get(0))),
                "folders that became empty are removed");
    }

    @Test
    void onlyAsManyTorrentsAsTheQueueAllowsRunAtOnce() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            // A peer that accepts and never speaks keeps a download busy without finishing it.
            tracker.setPeers(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), silent.getLocalPort())));
            manager.updateSettings(manager.settings().withMaxActiveDownloads(1));
            Torrent multi = ManagerFixtures.load(MULTI);
            String multiId = multi.infoHash().hex();

            manager.addTorrent(singleFile, tmp.resolve("first"));
            manager.addTorrent(ManagerFixtures.torrentFile(MULTI, tracker.announceUrl()), tmp.resolve("second"));

            awaitState(manager, singleId, TorrentState.DOWNLOADING);
            assertEquals(TorrentState.QUEUED, manager.status(multiId).orElseThrow().state());

            manager.pause(singleId);
            TorrentStatus second = await(manager, multiId, s -> s.state() != TorrentState.QUEUED);
            assertNotEquals(TorrentState.PAUSED, second.state());
        }
    }

    @Test
    void aTorrentThatCannotFindPeersFailsWithAReasonAndResumingTriesAgain() throws Exception {
        tracker.setPeers(List.of());
        manager.addTorrent(singleFile, tmp.resolve("lonely"));

        TorrentStatus failed = awaitState(manager, singleId, TorrentState.ERROR);
        assertTrue(failed.error().isPresent());
        assertFalse(failed.error().get().isBlank());

        int announces = tracker.events().size();
        manager.resume(singleId);
        awaitState(manager, singleId, TorrentState.ERROR);
        assertTrue(tracker.events().size() > announces, "resume should have announced again");
    }

    @Test
    void piecesAlreadyOnDiskAreKeptWhenADownloadResumes() throws Exception {
        tracker.setPeers(List.of());
        Path dir = tmp.resolve("partial");
        Files.createDirectories(dir);
        byte[] first = java.util.Arrays.copyOf(ManagerFixtures.payload(50000), 16384);
        Files.write(dir.resolve(single.info().name()), first);

        manager.addTorrent(singleFile, dir);
        TorrentStatus failed = awaitState(manager, singleId, TorrentState.ERROR);

        assertEquals(16384, failed.bytesDone(), "the verified first piece should be counted");
        assertEquals(16384, failed.files().get(0).bytesDone());
    }

    @Test
    void aTorrentLimitSlowsItsDownloadAndShowsInTheStatus() throws Exception {
        startSeeder();
        Path dir = tmp.resolve("slow");
        manager.addTorrent(singleFile, dir);
        Bandwidth cap = new Bandwidth(20_000, 0);
        manager.setTorrentLimits(singleId, cap);
        assertEquals(cap, manager.status(singleId).orElseThrow().limits());
        long start = System.nanoTime();

        awaitState(manager, singleId, TorrentState.SEEDING);

        long millis = (System.nanoTime() - start) / 1_000_000;
        // 50,000 bytes at 20,000 per second, with a one second burst allowed: well over a second.
        assertTrue(millis >= 1000, "finished in " + millis + " ms");
        assertArrayEquals(ManagerFixtures.payload(50000), Files.readAllBytes(dir.resolve(single.info().name())));
    }

    @Test
    void theGlobalLimitIsPartOfTheSettingsAndAppliesToEveryTorrent() throws Exception {
        startSeeder();
        manager.updateSettings(manager.settings().withGlobalLimits(new Bandwidth(20_000, 0)));
        assertEquals(20_000, manager.settings().globalLimits().downloadBytesPerSecond());
        Path dir = tmp.resolve("global");
        manager.addTorrent(singleFile, dir);
        long start = System.nanoTime();

        awaitState(manager, singleId, TorrentState.SEEDING);

        assertTrue((System.nanoTime() - start) / 1_000_000 >= 1000);
    }

    @Test
    void aMagnetLinkFetchesItsMetadataFromAPeerAndThenDownloads() throws Exception {
        startSeeder();
        int seedPort = seeder.stats().listenPort();
        String magnet = "magnet:?xt=urn:btih:" + singleId + "&dn=from-magnet&tr="
                + java.net.URLEncoder.encode(tracker.announceUrl(), java.nio.charset.StandardCharsets.UTF_8)
                + "&x.pe=127.0.0.1:" + seedPort;
        Path dir = tmp.resolve("magnet");

        TorrentStatus added = manager.addMagnet(magnet, dir);
        assertEquals(singleId, added.id());
        assertEquals("from-magnet", added.name());
        assertEquals(0, added.totalBytes());

        TorrentStatus done = awaitState(manager, singleId, TorrentState.SEEDING);

        assertEquals(single.info().name(), done.name());
        assertEquals(50000, done.totalBytes());
        assertArrayEquals(ManagerFixtures.payload(50000), Files.readAllBytes(dir.resolve(single.info().name())));
    }

    @Test
    void aPeerAskingForAnUnknownTorrentIsRefusedOnTheSharedPort() throws Exception {
        Path dir = tmp.resolve("complete");
        ManagerFixtures.writeContent(single, dir);
        manager.addTorrent(singleFile, dir);
        awaitState(manager, singleId, TorrentState.SEEDING);

        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), manager.stats().listenPort())) {
            socket.setSoTimeout(3000);
            var stranger = new com.vikasdubey.torrential.metainfo.Sha1Hash(new byte[20]);
            socket.getOutputStream().write(Handshake.of(stranger, PeerId.generate()).encode());
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void callsFromManyThreadsAtOnceLeaveTheManagerConsistent() throws Exception {
        startSeeder();
        Torrent multi = ManagerFixtures.load(MULTI);
        String multiId = multi.infoHash().hex();
        byte[] multiFile = ManagerFixtures.torrentFile(MULTI, tracker.announceUrl());
        manager.addTorrent(singleFile, tmp.resolve("busy-one"));
        manager.addTorrent(multiFile, tmp.resolve("busy-two"));
        List<Throwable> failures = new CopyOnWriteArrayList<>();

        List<Thread> threads = new java.util.ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int seed = t;
            threads.add(Thread.ofVirtual().start(() -> {
                java.util.Random random = new java.util.Random(seed);
                for (int i = 0; i < 40; i++) {
                    String id = random.nextBoolean() ? singleId : multiId;
                    try {
                        switch (random.nextInt(4)) {
                            case 0 -> manager.pause(id);
                            case 1 -> manager.resume(id);
                            case 2 -> manager.setTorrentLimits(id, new Bandwidth(random.nextInt(50_000), 0));
                            default -> manager.list();
                        }
                    } catch (RuntimeException e) {
                        failures.add(e);
                    }
                }
            }));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertTrue(failures.isEmpty(), failures.toString());

        manager.setTorrentLimits(singleId, Bandwidth.UNLIMITED);
        manager.resume(singleId);
        awaitState(manager, singleId, TorrentState.SEEDING);
        assertEquals(2, manager.list().size());
    }

    @Test
    void methodsFailCleanlyOnceTheManagerIsClosed() {
        manager.close();
        assertThrows(IllegalStateException.class, () -> manager.addTorrent(singleFile, null));
        manager.close();
    }

    private void awaitAnnounce(String event) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!tracker.events().contains(event) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }

    /** Sends a handshake for the fixture torrent to the port; true if the engine answers with one. */
    private boolean handshakeIsAnswered(int port) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(3000);
            PeerId probe = PeerId.generate();
            socket.getOutputStream().write(Handshake.withExtensionProtocol(single.infoHash(), probe).encode());
            socket.getOutputStream().flush();
            byte[] reply = new byte[Handshake.LENGTH];
            int read = 0;
            while (read < reply.length) {
                int n = socket.getInputStream().read(reply, read, reply.length - read);
                if (n < 0) {
                    return false;
                }
                read += n;
            }
            return true;
        } catch (java.net.SocketException | java.net.SocketTimeoutException refused) {
            return false;
        }
    }
}
