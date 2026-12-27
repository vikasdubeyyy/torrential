package com.vikasdubey.torrential.magnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.ByteSpan;
import com.vikasdubey.torrential.bencode.SpannedValue;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MagnetResolverTest {

    private static final PeerId OUR_ID = new PeerId("-TR0001-515151515151".getBytes(StandardCharsets.US_ASCII));
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final byte[] TORRENT_BYTES;
    private static final byte[] INFO;
    private static final Sha1Hash INFO_HASH;

    static {
        try (InputStream in = MagnetResolverTest.class.getResourceAsStream(
                "/torrents/debian-13.7.0-amd64-netinst.iso.torrent")) {
            TORRENT_BYTES = in.readAllBytes();
            SpannedValue spanned = Bencode.decodeWithSpans(TORRENT_BYTES);
            ByteSpan info = spanned.topLevelSpans().get("info");
            INFO = info.slice(TORRENT_BYTES);
            INFO_HASH = Sha1Hash.of(INFO);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String magnet(String... extra) {
        StringBuilder link = new StringBuilder("magnet:?xt=urn:btih:").append(INFO_HASH.hex());
        for (String parameter : extra) {
            link.append('&').append(parameter);
        }
        return link.toString();
    }

    private static String directPeer(FakeMetadataPeer peer) {
        return "x.pe=" + peer.address().getAddress().getHostAddress() + "%3A" + peer.address().getPort();
    }

    @Test
    void resolvesTheTorrentFromADirectPeer() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD)) {
            MagnetLink link = MagnetLink.parse(magnet(directPeer(peer)));

            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT);

            assertEquals(INFO_HASH, torrent.infoHash());
            assertEquals("debian-13.7.0-amd64-netinst.iso", torrent.info().name());
            assertEquals(3024, torrent.info().pieceCount());
            assertNull(torrent.announce());
        }
    }

    @Test
    void resolvedTorrentKeepsTheMagnetsTrackers() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD)) {
            // No tracker here answers, so the direct peer is the only source. The tracker is still recorded.
            MagnetLink link = MagnetLink.parse(magnet(directPeer(peer), "tr=udp%3A%2F%2F127.0.0.1%3A9"));

            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT);

            assertEquals("udp://127.0.0.1:9", torrent.announce());
            assertEquals(List.of(List.of("udp://127.0.0.1:9")), torrent.announceList());
        }
    }

    @Test
    void getsPeersFromTheMagnetsHttpTracker() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD);
                TrackerStub tracker = new TrackerStub(peer.address())) {
            String trackerParameter = "tr=" + tracker.url().replace(":", "%3A").replace("/", "%2F");
            MagnetLink link = MagnetLink.parse(magnet(trackerParameter));

            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT);

            assertEquals(INFO_HASH, torrent.infoHash());
            assertEquals(tracker.url(), torrent.announce());
        }
    }

    @Test
    void aRefusingPeerDoesNotStopAGoodOne() throws Exception {
        try (FakeMetadataPeer refusing = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.REJECT);
                FakeMetadataPeer good = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD)) {
            MagnetLink link = MagnetLink.parse(magnet(directPeer(refusing), directPeer(good)));

            assertEquals(INFO_HASH, MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT).infoHash());
        }
    }

    @Test
    void failsWhenEveryPeerSendsCorruptMetadata() throws Exception {
        try (FakeMetadataPeer corrupt = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.CORRUPT)) {
            MagnetLink link = MagnetLink.parse(magnet(directPeer(corrupt)));

            IOException e = assertThrows(IOException.class, () -> MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT));
            assertTrue(e.getMessage().contains("info-hash"), e.getMessage());
        }
    }

    @Test
    void failsClearlyWhenTheLinkHasNoPeersOrTrackers() {
        MagnetLink link = MagnetLink.parse(magnet());

        IOException e = assertThrows(IOException.class, () -> MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT));
        assertTrue(e.getMessage().contains("no peers"), e.getMessage());
    }

    // ---------------------------------------------------------------------------------- the failures seen on a real network

    /** A loopback port with nothing listening, so connecting is refused at once, like a stale peer. */
    private static String deadPeer() throws IOException {
        try (java.net.ServerSocket closed = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return "x.pe=127.0.0.1%3A" + closed.getLocalPort();
        }
    }

    @Test
    void triesPeersBeyondTheFirstThirtyWhenTheEarlyOnesAreDead() throws Exception {
        try (FakeMetadataPeer good = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD)) {
            List<String> parameters = new java.util.ArrayList<>();
            for (int i = 0; i < 40; i++) {
                parameters.add(deadPeer());
            }
            parameters.add(directPeer(good));
            MagnetLink link = MagnetLink.parse(magnet(parameters.toArray(String[]::new)));

            assertEquals(INFO_HASH, MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT).infoHash());
        }
    }

    @Test
    void doesNotWaitForTheDhtBeforeAskingTrackers() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD);
                TrackerStub tracker = new TrackerStub(peer.address())) {
            MagnetLink link = MagnetLink.parse(magnet("tr=" + tracker.url().replace(":", "%3A").replace("/", "%2F")));
            // A DHT that is still starting and never becomes ready, as a slow bootstrap looks.
            java.util.concurrent.CompletableFuture<com.vikasdubey.torrential.dht.DhtNode> notReady =
                    new java.util.concurrent.CompletableFuture<>();

            long start = System.nanoTime();
            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, MagnetResolver.Search.once(TIMEOUT), notReady);

            assertEquals(INFO_HASH, torrent.infoHash());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 4, "the tracker's peers were used at once");
        }
    }

    @Test
    void keepsAskingTheTrackerUntilAPeerAppears() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD);
                TrackerStub tracker = new TrackerStub(peer.address(), 2)) {
            MagnetLink link = MagnetLink.parse(magnet("tr=" + tracker.url().replace(":", "%3A").replace("/", "%2F")));
            MagnetResolver.Search search = new MagnetResolver.Search(TIMEOUT, Duration.ofSeconds(15), Duration.ofMillis(200));

            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, search, null);

            assertEquals(INFO_HASH, torrent.infoHash());
            assertTrue(tracker.announces() >= 3, "it asked again after the empty answers: " + tracker.announces());
        }
    }

    @Test
    void givesUpAfterTheOverallTimeAndSaysSo() throws Exception {
        try (TrackerStub tracker = new TrackerStub(new InetSocketAddress(InetAddress.getLoopbackAddress(), 9), Integer.MAX_VALUE)) {
            MagnetLink link = MagnetLink.parse(magnet("tr=" + tracker.url().replace(":", "%3A").replace("/", "%2F")));
            MagnetResolver.Search search = new MagnetResolver.Search(TIMEOUT, Duration.ofSeconds(1), Duration.ofMillis(200));

            long start = System.nanoTime();
            IOException e = assertThrows(IOException.class, () -> MagnetResolver.resolve(link, OUR_ID, 6881, search, null));

            assertTrue(e.getMessage().contains("no peers"), e.getMessage());
            assertTrue(e.getMessage().contains("gave up after 1 seconds"), e.getMessage());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 4);
        }
    }

    // ------------------------------------------------------------------------------------------- the exact source (xs)

    private static HttpServer serve(byte[] body, int status) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/t.torrent", exchange -> {
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static String exactSource(HttpServer server) {
        return "xs=http%3A%2F%2F127.0.0.1%3A" + server.getAddress().getPort() + "%2Ft.torrent";
    }

    @Test
    void fetchesTheTorrentFileFromTheExactSourceWithoutAnyPeer() throws Exception {
        HttpServer server = serve(TORRENT_BYTES, 200);
        try {
            MagnetLink link = MagnetLink.parse(magnet(exactSource(server), "tr=udp%3A%2F%2F127.0.0.1%3A9",
                    "ws=http%3A%2F%2Fexample.com%2Ffiles%2F"));

            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT);

            assertEquals(INFO_HASH, torrent.infoHash());
            assertEquals("debian-13.7.0-amd64-netinst.iso", torrent.info().name());
            assertTrue(torrent.announceList().stream().anyMatch(tier -> tier.contains("udp://127.0.0.1:9")),
                    "the link's tracker is kept: " + torrent.announceList());
            assertTrue(torrent.webSeeds().contains("http://example.com/files/"), "the link's web seed is kept");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anExactSourceThatIsADifferentTorrentIsNotUsed() throws Exception {
        byte[] other;
        try (InputStream in = MagnetResolverTest.class.getResourceAsStream("/torrents/fixture-single.torrent")) {
            other = in.readAllBytes();
        }
        HttpServer server = serve(other, 200);
        try {
            MagnetLink link = MagnetLink.parse(magnet(exactSource(server)));

            IOException e = assertThrows(IOException.class, () -> MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT));
            assertTrue(e.getMessage().contains("no peers"), e.getMessage());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anExactSourceThatAnswersWithAnErrorOrGarbageIsIgnoredAndPeersStillWork() throws Exception {
        HttpServer missing = serve(new byte[0], 404);
        HttpServer garbage = serve("this is not a torrent".getBytes(StandardCharsets.US_ASCII), 200);
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD)) {
            MagnetLink link = MagnetLink.parse(magnet(exactSource(missing), exactSource(garbage), directPeer(peer)));

            assertEquals(INFO_HASH, MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT).infoHash());
        } finally {
            missing.stop(0);
            garbage.stop(0);
        }
    }

    @Test
    void aFileThatIsFarTooLargeIsRefusedNotLoadedIntoMemory() throws Exception {
        HttpServer server = serve(new byte[9 * 1024 * 1024], 200);
        try {
            MagnetLink link = MagnetLink.parse(magnet(exactSource(server)));

            assertThrows(IOException.class, () -> MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT));
        } finally {
            server.stop(0);
        }
    }

    /** A tracker on loopback that answers every announce with one peer. */
    private static final class TrackerStub implements AutoCloseable {
        private final HttpServer server;
        private final java.util.concurrent.atomic.AtomicInteger announces = new java.util.concurrent.atomic.AtomicInteger();

        TrackerStub(InetSocketAddress peer) throws IOException {
            this(peer, 0);
        }

        /** @param emptyAnswersFirst how many announces get an answer with no peers before the peer is given out */
        TrackerStub(InetSocketAddress peer, int emptyAnswersFirst) throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/announce", exchange -> {
                boolean empty = announces.getAndIncrement() < emptyAnswersFirst;
                byte[] compact = new byte[empty ? 0 : 6];
                if (!empty) {
                    byte[] address = peer.getAddress().getAddress();
                    System.arraycopy(address, 0, compact, 0, 4);
                    compact[4] = (byte) (peer.getPort() >> 8);
                    compact[5] = (byte) peer.getPort();
                }
                byte[] reply = Bencode.encode(new BDict(Map.of(
                        "interval", new BInteger(60),
                        "peers", new BString(compact))));
                exchange.sendResponseHeaders(200, reply.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(reply);
                }
            });
            server.start();
        }

        int announces() {
            return announces.get();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/announce";
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
