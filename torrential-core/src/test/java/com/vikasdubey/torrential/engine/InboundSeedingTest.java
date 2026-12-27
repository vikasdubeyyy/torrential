package com.vikasdubey.torrential.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.vikasdubey.torrential.download.DownloadListener;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves a second client can download from our seeder through its real listener, reaching it the
 * way a peer on the network would: at one of the machine's own interface addresses, not at
 * loopback. The seeder listens on every interface, as it does in normal use. This is as close to
 * inbound seeding as a test can get without a second machine. It cannot show that a router lets
 * outside peers in.
 */
class InboundSeedingTest {

    private static final PeerId SEEDER_ID = new PeerId("-TR0001-565656565656".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId DOWNLOADER_ID = new PeerId("-TR0001-787878787878".getBytes(StandardCharsets.US_ASCII));

    @TempDir
    Path tmp;

    /** An IPv4 address of this machine that is not loopback, or empty when it has none. */
    private static Optional<InetAddress> networkAddress() throws IOException {
        return Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                .filter(network -> {
                    try {
                        return network.isUp() && !network.isLoopback();
                    } catch (IOException unreadable) {
                        return false;
                    }
                })
                .flatMap(network -> Collections.list(network.getInetAddresses()).stream())
                .filter(address -> address instanceof Inet4Address && !address.isLinkLocalAddress())
                .findFirst();
    }

    @Test
    void aSecondClientDownloadsFromOurSeederThroughItsRealListenerOnTheNetworkAddress() throws Exception {
        Optional<InetAddress> network = networkAddress();
        assumeTrue(network.isPresent(), "this machine has no non-loopback IPv4 address");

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
        InetSocketAddress seederAddress = new InetSocketAddress(network.get(), seedPort);
        try (FakeTracker tracker = new FakeTracker()) {
            tracker.setPeers(List.of(seederAddress));
            Torrent announcing = new Torrent(tracker.announceUrl(), List.of(), torrent.creationDate(),
                    torrent.comment(), torrent.createdBy(), torrent.infoHash(), torrent.info(),
                    torrent.infoDictionary(), torrent.webSeeds());

            TorrentSession seeder = new TorrentSession(announcing, seedDir, SEEDER_ID, seedPort, 1,
                    DownloadListener.NONE);
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            try {
                Future<?> seeding = pool.submit(() -> {
                    seeder.run(true);
                    return null;
                });
                waitUntilReachable(seederAddress);

                new TorrentSession(announcing, downloadDir, DOWNLOADER_ID, 0, 4, DownloadListener.NONE).run(false);

                assertArrayEquals(payload, Files.readAllBytes(downloadDir.resolve(torrent.info().name())));
                seeder.close();
                seeding.get(10, TimeUnit.SECONDS);
            } finally {
                seeder.close();
                pool.close();
            }
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /** Waits until the address accepts connections, so the downloader does not race the seeder's bind. */
    private static void waitUntilReachable(InetSocketAddress address) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            try (Socket probe = new Socket()) {
                probe.connect(address, 500);
                return;
            } catch (IOException notYet) {
                Thread.sleep(20);
            }
        }
        throw new AssertionError("seeder never became reachable at " + address);
    }
}
