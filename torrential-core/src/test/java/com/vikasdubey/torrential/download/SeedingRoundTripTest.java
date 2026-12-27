package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.upload.TorrentSeeder;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A downloader fetches from our own seeder over loopback, with both sides sharing one ledger. */
class SeedingRoundTripTest {

    private static final Duration ROUND = Duration.ofMillis(50);
    private static final PeerId SEEDER_ID = new PeerId("-TR0001-777777777777".getBytes(StandardCharsets.US_ASCII));

    @TempDir
    Path seedDir;

    @TempDir
    Path downloadDir;

    private Torrent torrent;
    private byte[] payload;

    private void loadFixture() throws IOException {
        torrent = Torrents.load(Torrents.SINGLE);
        payload = Torrents.singleFilePayload();
        Files.write(seedDir.resolve(Torrents.singleFileName()), payload);
    }

    private static BitSet allPieces(int count) {
        BitSet all = new BitSet();
        all.set(0, count);
        return all;
    }

    @Test
    void downloaderFetchesEveryPieceFromASeeder() throws Exception {
        loadFixture();
        PeerLedger ledger = new PeerLedger();
        ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());

        try (TorrentSeeder seeder = new TorrentSeeder(torrent, new PieceStore(FileLayout.of(torrent.info()), seedDir),
                SEEDER_ID, ledger, allPieces(torrent.info().pieceCount()), ROUND)) {
            seeder.start(server);
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());

            new TorrentDownloader(torrent, downloadDir, new PeerId("-TR0001-888888888888".getBytes(StandardCharsets.US_ASCII)),
                    DownloadListener.NONE, ledger).download(List.of(address), 1);
        }

        assertArrayEquals(payload, Files.readAllBytes(downloadDir.resolve(Torrents.singleFileName())));
    }

    @Test
    void twoDownloadersCanBothFinishFromOneSeeder() throws Exception {
        loadFixture();
        PeerLedger ledger = new PeerLedger();
        ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Path first = downloadDir.resolve("first");
        Path second = downloadDir.resolve("second");

        try (TorrentSeeder seeder = new TorrentSeeder(torrent, new PieceStore(FileLayout.of(torrent.info()), seedDir),
                SEEDER_ID, ledger, allPieces(torrent.info().pieceCount()), ROUND)) {
            seeder.start(server);
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());

            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<?> a = pool.submit(() -> download(first, "-TR0001-101010101010", address, ledger));
                Future<?> b = pool.submit(() -> download(second, "-TR0001-202020202020", address, ledger));
                a.get();
                b.get();
            }
        }

        assertArrayEquals(payload, Files.readAllBytes(first.resolve(Torrents.singleFileName())));
        assertArrayEquals(payload, Files.readAllBytes(second.resolve(Torrents.singleFileName())));
    }

    private void download(Path out, String peerId, InetSocketAddress address, PeerLedger ledger) {
        try {
            new TorrentDownloader(torrent, out, new PeerId(peerId.getBytes(StandardCharsets.US_ASCII)),
                    DownloadListener.NONE, ledger).download(List.of(address), 1);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
