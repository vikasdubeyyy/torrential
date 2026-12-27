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

    /** A tracker on loopback that answers every announce with one peer. */
    private static final class TrackerStub implements AutoCloseable {
        private final HttpServer server;

        TrackerStub(InetSocketAddress peer) throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/announce", exchange -> {
                byte[] compact = new byte[6];
                byte[] address = peer.getAddress().getAddress();
                System.arraycopy(address, 0, compact, 0, 4);
                compact[4] = (byte) (peer.getPort() >> 8);
                compact[5] = (byte) peer.getPort();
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

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/announce";
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
