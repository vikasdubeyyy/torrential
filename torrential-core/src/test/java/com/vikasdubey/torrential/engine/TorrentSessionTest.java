package com.vikasdubey.torrential.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.vikasdubey.torrential.download.DownloadListener;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Two sessions find each other through a tracker: one seeds the file, the other downloads it. */
class TorrentSessionTest {

    private static final PeerId SEEDER_ID = new PeerId("-TR0001-121212121212".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId DOWNLOADER_ID = new PeerId("-TR0001-343434343434".getBytes(StandardCharsets.US_ASCII));

    @TempDir
    Path tmp;

    @Test
    void downloaderFetchesTheFileFromASeedingSessionFoundThroughTheTracker() throws Exception {
        Torrent torrent;
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        byte[] payload = new byte[50000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        Path seedDir = Files.createDirectories(tmp.resolve("seed"));
        Path downloadDir = tmp.resolve("download");
        Files.write(seedDir.resolve(torrent.info().name()), payload);

        int seedPort = freePort();
        try (FakeTracker tracker = new FakeTracker()) {
            tracker.setPeers(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), seedPort)));
            Torrent announcing = withTracker(torrent, tracker.announceUrl());

            TorrentSession seeder = new TorrentSession(announcing, seedDir, SEEDER_ID, seedPort, 1,
                    com.vikasdubey.torrential.download.DownloadListener.NONE);
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            try {
                Future<?> seeding = pool.submit(() -> {
                    seeder.run(true);
                    return null;
                });
                waitUntilListening(seedPort);

                TorrentSession downloader = new TorrentSession(announcing, downloadDir, DOWNLOADER_ID, 0, 4,
                        com.vikasdubey.torrential.download.DownloadListener.NONE);
                downloader.run(false);

                assertArrayEquals(payload, Files.readAllBytes(downloadDir.resolve(torrent.info().name())));

                seeder.close();
                seeding.get(10, TimeUnit.SECONDS);
            } finally {
                seeder.close();
                pool.close();
            }

            List<String> events = tracker.events();
            assertTrue(events.contains("started"), events.toString());
            assertTrue(events.contains("completed"), events.toString());
            assertTrue(events.contains("stopped"), events.toString());
        }
    }

    @Test
    void ourOwnAddressInThePeerListIsNeverContacted() throws Exception {
        Torrent torrent;
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        byte[] payload = new byte[50000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        Path seedDir = Files.createDirectories(tmp.resolve("seed"));
        Path downloadDir = tmp.resolve("download");
        Files.write(seedDir.resolve(torrent.info().name()), payload);

        int seedPort = freePort();
        int ownPort = freePort();
        List<InetSocketAddress> contacted = new CopyOnWriteArrayList<>();
        DownloadListener recording = new DownloadListener() {
            @Override
            public void pieceVerified(int pieceIndex, int completedPieces, int totalPieces) { }

            @Override
            public void peerFailed(InetSocketAddress peer, String reason) {
                contacted.add(peer);
            }
        };
        InetSocketAddress own = new InetSocketAddress(InetAddress.getLoopbackAddress(), ownPort);
        try (FakeTracker tracker = new FakeTracker()) {
            // The tracker lists us first, as it does once we have announced.
            tracker.setPeers(List.of(own, new InetSocketAddress(InetAddress.getLoopbackAddress(), seedPort)));
            Torrent announcing = withTracker(torrent, tracker.announceUrl());

            TorrentSession seeder = new TorrentSession(announcing, seedDir, SEEDER_ID, seedPort, 1,
                    com.vikasdubey.torrential.download.DownloadListener.NONE);
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            try {
                Future<?> seeding = pool.submit(() -> {
                    seeder.run(true);
                    return null;
                });
                waitUntilListening(seedPort);

                // One connection slot: spending it on ourselves would leave no time for the real seeder.
                new TorrentSession(announcing, downloadDir, DOWNLOADER_ID, ownPort, 1, recording).run(false);

                assertArrayEquals(payload, Files.readAllBytes(downloadDir.resolve(torrent.info().name())));
                assertTrue(contacted.isEmpty(), "tried to connect to ourselves: " + contacted);
                seeder.close();
                seeding.get(10, TimeUnit.SECONDS);
            } finally {
                seeder.close();
                pool.close();
            }
        }
    }

    @Test
    void aTorrentWithAWebSeedDownloadsEvenWhenNoPeerIsFound() throws Exception {
        Torrent torrent;
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        byte[] payload = new byte[50000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        web.createContext("/", exchange -> {
            String[] bounds = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
            byte[] body = java.util.Arrays.copyOfRange(payload, Integer.parseInt(bounds[0]), Integer.parseInt(bounds[1]) + 1);
            exchange.sendResponseHeaders(206, body.length);
            try (java.io.OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        web.start();
        try (FakeTracker tracker = new FakeTracker()) {
            tracker.setPeers(List.of());
            Torrent webSeeded = new Torrent(tracker.announceUrl(), List.of(), torrent.creationDate(),
                    torrent.comment(), torrent.createdBy(), torrent.infoHash(), torrent.info(),
                    torrent.infoDictionary(), List.of("http://127.0.0.1:" + web.getAddress().getPort() + "/file"));

            new TorrentSession(webSeeded, tmp.resolve("download"), DOWNLOADER_ID, 0, 4, DownloadListener.NONE)
                    .run(false);

            assertArrayEquals(payload, Files.readAllBytes(tmp.resolve("download").resolve(torrent.info().name())));
        } finally {
            web.stop(0);
        }
    }

    @Test
    void aPeerTheTrackerOnlyListsLaterIsStillUsed() throws Exception {
        Torrent torrent;
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        byte[] payload = new byte[50000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        Path seedDir = Files.createDirectories(tmp.resolve("seed"));
        Path downloadDir = tmp.resolve("download");
        Files.write(seedDir.resolve(torrent.info().name()), payload);

        int seedPort = freePort();
        HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        try (FakeTracker tracker = new FakeTracker()) {
            // The web seed never delivers. Once it is asked, the tracker starts listing the seeder.
            web.createContext("/", exchange -> {
                tracker.setPeers(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), seedPort)));
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            });
            web.start();
            Torrent announcing = withTracker(torrent, tracker.announceUrl());
            TorrentSession seeder = new TorrentSession(announcing, seedDir, SEEDER_ID, seedPort, 1,
                    DownloadListener.NONE);
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            try {
                Future<?> seeding = pool.submit(() -> {
                    seeder.run(true);
                    return null;
                });
                waitUntilListening(seedPort);
                tracker.setPeers(List.of());

                Torrent webSeeded = new Torrent(tracker.announceUrl(), List.of(), torrent.creationDate(),
                        torrent.comment(), torrent.createdBy(), torrent.infoHash(), torrent.info(),
                        torrent.infoDictionary(), List.of("http://127.0.0.1:" + web.getAddress().getPort() + "/file"));
                TorrentSession downloader = new TorrentSession(webSeeded, downloadDir, DOWNLOADER_ID, 0, 4,
                        DownloadListener.NONE);
                downloader.peerRetry(Duration.ofMillis(100));
                downloader.run(false);

                assertArrayEquals(payload, Files.readAllBytes(downloadDir.resolve(torrent.info().name())));
                seeder.close();
                seeding.get(10, TimeUnit.SECONDS);
            } finally {
                seeder.close();
                pool.close();
            }
        } finally {
            web.stop(0);
        }
    }

    @Test
    void closingDoesNotWaitForASlowTrackerToAcceptTheGoodbye() throws Exception {
        Torrent torrent;
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        try (FakeTracker tracker = new FakeTracker()) {
            tracker.delayStopped(8000);
            // The whole file is already there, so the session seeds, and stays open until we close it.
            byte[] payload = new byte[50000];
            for (int i = 0; i < payload.length; i++) {
                payload[i] = (byte) ((i * 7 + 3) & 0xFF);
            }
            Files.write(Files.createDirectories(tmp.resolve("download")).resolve(torrent.info().name()), payload);
            TorrentSession session = new TorrentSession(withTracker(torrent, tracker.announceUrl()),
                    tmp.resolve("download"), DOWNLOADER_ID, 0, 4, DownloadListener.NONE);
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            Future<?> running = pool.submit(() -> {
                session.run(true);
                return null;
            });
            try {
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (!tracker.events().contains("started") && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                long before = System.nanoTime();
                session.close();
                long millis = (System.nanoTime() - before) / 1_000_000;

                assertTrue(millis < 4000, "close took " + millis + " ms");
                assertTrue(tracker.events().contains("stopped"), tracker.events().toString());
            } finally {
                session.close();
                running.cancel(true);
                pool.close();
            }
        }
    }

    /** A copy of the torrent whose only tracker is the fake one. */
    private static Torrent withTracker(Torrent torrent, String announceUrl) {
        return new Torrent(announceUrl, List.of(), torrent.creationDate(), torrent.comment(),
                torrent.createdBy(), torrent.infoHash(), torrent.info(), torrent.infoDictionary(), torrent.webSeeds());
    }

    /** A port that was free a moment ago. Good enough for a loopback test. */
    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    /** Waits until something accepts connections on the port, so the downloader does not race the seeder's bind. */
    private static void waitUntilListening(int port) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                new Socket(InetAddress.getLoopbackAddress(), port).close();
                return;
            } catch (IOException notYet) {
                Thread.sleep(20);
            }
        }
        throw new AssertionError("seeder never started listening on " + port);
    }
}
