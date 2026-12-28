package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.download.FakeSwarm.Behaviour;
import com.vikasdubey.torrential.download.FakeSwarm.Peer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TorrentDownloaderTest {

    private static final PeerId OUR_ID = new PeerId("-TR0001-444444444444".getBytes(StandardCharsets.US_ASCII));
    private static final int SINGLE_PIECES = 4;
    private static final int MULTI_PIECES = 3;

    @TempDir
    Path tmp;

    /** Records what the engine reports, for assertions. Safe to use from worker threads. */
    private static final class Events implements DownloadListener {
        final Set<Integer> verified = ConcurrentHashMap.newKeySet();
        final ConcurrentLinkedQueue<InetSocketAddress> failedPeers = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<String> failureReasons = new ConcurrentLinkedQueue<>();

        @Override
        public void pieceVerified(int pieceIndex, int completedPieces, int totalPieces) {
            verified.add(pieceIndex);
        }

        @Override
        public void peerFailed(InetSocketAddress peer, String reason) {
            failedPeers.add(peer);
            failureReasons.add(reason);
        }
    }

    @Test
    void downloadsTheWholeSingleFileFromHonestPeers() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.HONEST, SINGLE_PIECES),
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 2);
        }

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void reportsEveryVerifiedPiece() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        Events events = new Events();

        try (FakeSwarm swarm = new FakeSwarm(torrent, Torrents.singleFilePayload(), List.of(
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, events).download(swarm.addresses(), 1);
        }

        assertEquals(Set.of(0, 1, 2, 3), events.verified);
    }

    @Test
    void dropsCorruptAndChokingPeersAndFinishesWithTheHonestOne() throws Exception {
        // One connection at a time, so the peers are tried in exactly this order.
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();
        Events events = new Events();

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.CORRUPT, SINGLE_PIECES),
                Peer.all(Behaviour.CHOKE_ON_REQUEST, SINGLE_PIECES),
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)))) {
            List<InetSocketAddress> addresses = swarm.addresses();
            new TorrentDownloader(torrent, tmp, OUR_ID, events).download(addresses, 1);

            assertEquals(List.of(addresses.get(0), addresses.get(1)), new ArrayList<>(events.failedPeers));
        }

        assertTrue(events.failureReasons.stream().anyMatch(r -> r.contains("hash")), events.failureReasons.toString());
        assertTrue(events.failureReasons.stream().anyMatch(r -> r.contains("choked")), events.failureReasons.toString());
        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
        assertEquals(Set.of(0, 1, 2, 3), events.verified);
    }

    @Test
    void splitsPiecesAcrossPeersThatHaveDifferentSubsets() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.of(Behaviour.HONEST, 0, 1),
                Peer.of(Behaviour.HONEST, 2, 3)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 2);
        }

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void failsCleanlyWhenNoPeerHasTheRemainingPieces() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);

        try (FakeSwarm swarm = new FakeSwarm(torrent, Torrents.singleFilePayload(), List.of(
                Peer.of(Behaviour.HONEST, 0, 1),
                Peer.of(Behaviour.HONEST, 0, 1)))) {
            IOException e = assertThrows(IOException.class,
                    () -> new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 2));
            assertTrue(e.getMessage().contains("2 of 4"), e.getMessage());
        }
    }

    /** A port that accepts connections and never says anything, so one worker stays busy for a while. */
    private static ServerSocket silentPeer() throws IOException {
        return new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
    }

    private static InetSocketAddress addressOf(ServerSocket socket) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), socket.getLocalPort());
    }

    @Test
    void asksForMorePeersWhenTheFirstOnesAreNoUse() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();

        try (ServerSocket silent = silentPeer();
                FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                        Peer.all(Behaviour.HONEST, SINGLE_PIECES)))) {
            List<InetSocketAddress> late = swarm.addresses();
            TorrentDownloader downloader = new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE);
            downloader.rediscoverPeers(() -> late, Duration.ofMillis(50));
            downloader.download(List.of(addressOf(silent)), 2);
        }

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void triesAPeerAgainWhenItIsOfferedAgainAndSurvivesAFailingSource() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        Events events = new Events();
        AtomicInteger calls = new AtomicInteger();

        try (ServerSocket silent = silentPeer()) {
            InetSocketAddress refused;
            try (ServerSocket closed = silentPeer()) {
                refused = addressOf(closed);
            }
            TorrentDownloader downloader = new TorrentDownloader(torrent, tmp, OUR_ID, events);
            downloader.rediscoverPeers(() -> {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("source broke");
                }
                return List.of(refused);
            }, Duration.ofMillis(50));

            assertThrows(IOException.class, () -> downloader.download(List.of(refused, addressOf(silent)), 2));

            assertTrue(events.failedPeers.stream().filter(refused::equals).count() > 1,
                    events.failedPeers.toString());
        }
    }

    @Test
    void tellsThePeerWhichPiecesItHasAsTheyArrive() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        FakeSwarm swarm = new FakeSwarm(torrent, Torrents.singleFilePayload(), List.of(
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)));
        try (swarm) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 1);
        }

        assertEquals(List.of("have 0", "have 1", "have 2", "have 3"),
                swarm.reports().stream().sorted().toList());
    }

    @Test
    void startsWithABitfieldOfThePiecesAlreadyOnDisk() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        FakeSwarm swarm = new FakeSwarm(torrent, Torrents.singleFilePayload(), List.of(
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)));
        java.util.BitSet onDisk = new java.util.BitSet();
        onDisk.set(0, 2);
        try (swarm) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE)
                    .download(swarm.addresses(), 1, onDisk);
        }

        assertEquals("bitfield 0,1", swarm.reports().get(0));
        assertEquals(List.of("have 2", "have 3"), swarm.reports().stream().skip(1).sorted().toList());
    }

    @Test
    void createsZeroLengthFilesOnceTheDownloadIsComplete() throws Exception {
        Torrent torrent = Torrents.load(Torrents.MULTI);
        byte[] payload = Torrents.multiFilePayload();

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.HONEST, MULTI_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 1);
        }

        Path root = tmp.resolve(Torrents.multiFileName());
        assertTrue(Files.exists(root.resolve("dir/empty.txt")));
        assertEquals(0, Files.size(root.resolve("dir/empty.txt")));
        assertArrayEquals(Torrents.slice(payload, 35, 5), Files.readAllBytes(root.resolve("dir/sub/last.txt")));
    }

    @Test
    void completeFileOnDiskNeedsNoPeers() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();
        Files.write(tmp.resolve(Torrents.singleFileName()), payload);

        new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(List.of(), 4);

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void resumesAfterAPartialDownloadAndRequestsOnlyMissingPieces() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();
        // Pieces 0 and 1 are good on disk. The rest of the file is still zeros.
        byte[] partial = new byte[payload.length];
        System.arraycopy(payload, 0, partial, 0, 2 * 16384);
        Files.write(tmp.resolve(Torrents.singleFileName()), partial);

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 1);
            assertEquals(Set.of(2, 3), new HashSet<>(swarm.requestedPieces()));
        }

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void redownloadsAPieceThatIsWrongOnDisk() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();
        byte[] onDisk = payload.clone();
        // Corrupt piece 2 on disk. The rest is correct.
        for (int i = 2 * 16384; i < 3 * 16384; i++) {
            onDisk[i] ^= 0x5A;
        }
        Files.write(tmp.resolve(Torrents.singleFileName()), onDisk);

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.HONEST, SINGLE_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 1);
            assertEquals(Set.of(2), new HashSet<>(swarm.requestedPieces()));
        }

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void trimsAFileThatIsLongerThanTheTorrent() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();
        byte[] oversized = new byte[payload.length + 100];
        System.arraycopy(payload, 0, oversized, 0, payload.length);
        Files.write(tmp.resolve(Torrents.singleFileName()), oversized);

        new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(List.of(), 1);

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void multiFileTorrentDownloadsFromTwoPeers() throws Exception {
        Torrent torrent = Torrents.load(Torrents.MULTI);
        byte[] payload = Torrents.multiFilePayload();

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.HONEST, MULTI_PIECES),
                Peer.all(Behaviour.HONEST, MULTI_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 2);
        }

        Path root = tmp.resolve(Torrents.multiFileName());
        assertArrayEquals(Torrents.slice(payload, 0, 10), Files.readAllBytes(root.resolve("readme.txt")));
        assertArrayEquals(Torrents.slice(payload, 10, 25), Files.readAllBytes(root.resolve("dir/data.bin")));
        assertArrayEquals(Torrents.slice(payload, 35, 5), Files.readAllBytes(root.resolve("dir/sub/last.txt")));
        assertEquals(0, Files.size(root.resolve("dir/empty.txt")));
    }

    @Test
    void resumeNeedsEveryFileOfAPieceToBeComplete() throws Exception {
        Torrent torrent = Torrents.load(Torrents.MULTI);
        byte[] payload = Torrents.multiFilePayload();
        Path root = tmp.resolve(Torrents.multiFileName());
        // readme.txt and dir/data.bin are complete, so pieces 0 and 1 (bytes 0 to 31) are done.
        // dir/sub/last.txt is missing, so piece 2 (bytes 32 to 39) is not.
        Files.createDirectories(root.resolve("dir"));
        Files.write(root.resolve("readme.txt"), Torrents.slice(payload, 0, 10));
        Files.write(root.resolve("dir/data.bin"), Torrents.slice(payload, 10, 25));

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.all(Behaviour.HONEST, MULTI_PIECES)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE).download(swarm.addresses(), 1);
            assertEquals(Set.of(2), new HashSet<>(swarm.requestedPieces()));
        }

        assertArrayEquals(Torrents.slice(payload, 35, 5), Files.readAllBytes(root.resolve("dir/sub/last.txt")));
    }

    @Test
    void learnsAPeerThroughExchangeAndFinishesWithIt() throws Exception {
        // Peer A has pieces 0 and 1, and shares peer B, which has 2 and 3. The downloader starts with A alone.
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        byte[] payload = Torrents.singleFilePayload();

        try (FakeSwarm swarm = new FakeSwarm(torrent, payload, List.of(
                Peer.of(Behaviour.HONEST, 0, 1).sharing(1),
                Peer.of(Behaviour.HONEST, 2, 3)))) {
            new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE)
                    .download(List.of(swarm.addresses().get(0)), 1);
        }

        assertArrayEquals(payload, Files.readAllBytes(tmp.resolve(Torrents.singleFileName())));
    }

    @Test
    void withoutExchangeTheSameSwarmLeavesTheDownloadIncomplete() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);

        try (FakeSwarm swarm = new FakeSwarm(torrent, Torrents.singleFilePayload(), List.of(
                Peer.of(Behaviour.HONEST, 0, 1),
                Peer.of(Behaviour.HONEST, 2, 3)))) {
            IOException e = assertThrows(IOException.class, () -> new TorrentDownloader(
                    torrent, tmp, OUR_ID, DownloadListener.NONE).download(List.of(swarm.addresses().get(0)), 1));
            assertTrue(e.getMessage().contains("incomplete"), e.getMessage());
        }
    }

    @Test
    void rejectsAZeroConnectionLimit() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        TorrentDownloader downloader = new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE);
        assertThrows(IllegalArgumentException.class, () -> downloader.download(List.of(), 0));
    }

    @Test
    void noPeersAtAllIsAnIncompleteDownload() throws Exception {
        Torrent torrent = Torrents.load(Torrents.SINGLE);
        TorrentDownloader downloader = new TorrentDownloader(torrent, tmp, OUR_ID, DownloadListener.NONE);

        IOException e = assertThrows(IOException.class, () -> downloader.download(List.of(), 4));
        assertTrue(e.getMessage().contains("incomplete"), e.getMessage());
    }
}
