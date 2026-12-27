package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the real client against a local tracker built on the JDK's HttpServer. */
class HttpTrackerClientTest {

    private static final Sha1Hash INFO_HASH = Sha1Hash.of("torrential test".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId PEER_ID = new PeerId("-TR0001-123456789012".getBytes(StandardCharsets.US_ASCII));

    private HttpServer server;
    private String baseUrl;

    /** Query parameters of the most recent announce, with values as raw decoded bytes. */
    private volatile Map<String, byte[]> lastQuery = Map.of();
    private volatile int status = 200;
    private volatile byte[] body = new byte[0];
    private volatile boolean sawUpgradeHeader;

    @BeforeEach
    void startTracker() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/announce", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopTracker() {
        server.stop(0);
    }

    @Test
    void announcesAndReadsCompactPeers() throws IOException {
        respondWith(Map.of(
                "interval", new BInteger(1800),
                "complete", new BInteger(5),
                "incomplete", new BInteger(7),
                "peers", new BString(concat(
                        new byte[] {(byte) 192, (byte) 168, 1, 1, 0x1A, (byte) 0xE1},
                        new byte[] {10, 0, 0, 2, (byte) 0xC8, (byte) 0xD5}))));

        AnnounceResponse response = client().announce(request(AnnounceEvent.STARTED));

        assertEquals(1800, response.intervalSeconds());
        assertEquals(5, response.seeders());
        assertEquals(7, response.leechers());
        assertNull(response.warningMessage());
        assertEquals(List.of(
                address(new byte[] {(byte) 192, (byte) 168, 1, 1}, 6881),
                address(new byte[] {10, 0, 0, 2}, 51413)), response.peers());
    }

    @Test
    void sendsEveryRequiredParameterWithBinaryValuesIntact() throws IOException {
        respondWith(Map.of("interval", new BInteger(60), "peers", new BString(new byte[0])));

        client().announce(request(AnnounceEvent.STARTED));

        Map<String, byte[]> query = lastQuery;
        assertArrayEquals(INFO_HASH.bytes(), query.get("info_hash"));
        assertArrayEquals(PEER_ID.bytes(), query.get("peer_id"));
        assertEquals("6881", text(query.get("port")));
        assertEquals("0", text(query.get("uploaded")));
        assertEquals("0", text(query.get("downloaded")));
        assertEquals("1000", text(query.get("left")));
        assertEquals("1", text(query.get("compact")));
        assertEquals("50", text(query.get("numwant")));
        assertEquals("started", text(query.get("event")));
    }

    @Test
    void periodicAnnounceOmitsEventParameter() throws IOException {
        respondWith(Map.of("interval", new BInteger(60), "peers", new BString(new byte[0])));

        client().announce(request(AnnounceEvent.NONE));

        assertFalse(lastQuery.containsKey("event"));
    }

    @Test
    void keepsExistingQueryParametersOfTheTrackerUrl() throws IOException {
        respondWith(Map.of("interval", new BInteger(60), "peers", new BString(new byte[0])));
        HttpTrackerClient client = new HttpTrackerClient(URI.create(baseUrl + "/announce?passkey=abc123"));

        client.announce(request(AnnounceEvent.NONE));

        assertEquals("abc123", text(lastQuery.get("passkey")));
        assertArrayEquals(INFO_HASH.bytes(), lastQuery.get("info_hash"));
    }

    @Test
    void readsNonCompactPeerList() throws IOException {
        BDict peer = new BDict(Map.of(
                "ip", new BString("127.0.0.1".getBytes(StandardCharsets.US_ASCII)),
                "port", new BInteger(6881)));
        respondWith(Map.of("interval", new BInteger(60), "peers", new BList(List.of(peer))));

        AnnounceResponse response = client().announce(request(AnnounceEvent.NONE));

        assertEquals(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), 6881)), response.peers());
    }

    @Test
    void readsIpv6PeersFromPeers6() throws IOException {
        byte[] loopback = new byte[16];
        loopback[15] = 1;
        respondWith(Map.of(
                "interval", new BInteger(60),
                "peers", new BString(new byte[0]),
                "peers6", new BString(concat(loopback, new byte[] {0x1A, (byte) 0xE1}))));

        AnnounceResponse response = client().announce(request(AnnounceEvent.NONE));

        assertEquals(List.of(address(loopback, 6881)), response.peers());
    }

    @Test
    void exposesWarningMessage() throws IOException {
        respondWith(Map.of(
                "interval", new BInteger(60),
                "peers", new BString(new byte[0]),
                "warning message", new BString("slow down".getBytes(StandardCharsets.UTF_8))));

        assertEquals("slow down", client().announce(request(AnnounceEvent.NONE)).warningMessage());
    }

    @Test
    void failureReasonBecomesTrackerException() {
        respondWith(Map.of("failure reason", new BString("torrent not registered".getBytes(StandardCharsets.UTF_8))));

        TrackerException e = assertThrows(TrackerException.class,
                () -> client().announce(request(AnnounceEvent.NONE)));
        assertTrue(e.getMessage().contains("torrent not registered"), e.getMessage());
    }

    @Test
    void httpErrorStatusBecomesTrackerException() {
        status = 500;
        body = new byte[0];

        TrackerException e = assertThrows(TrackerException.class,
                () -> client().announce(request(AnnounceEvent.NONE)));
        assertTrue(e.getMessage().contains("500"), e.getMessage());
    }

    @Test
    void missingIntervalBecomesTrackerException() {
        respondWith(Map.of("peers", new BString(new byte[0])));
        assertThrows(TrackerException.class, () -> client().announce(request(AnnounceEvent.NONE)));
    }

    @Test
    void malformedBencodeBecomesTrackerException() {
        status = 200;
        body = "d8:interval".getBytes(StandardCharsets.US_ASCII);
        assertThrows(TrackerException.class, () -> client().announce(request(AnnounceEvent.NONE)));
    }

    @Test
    void oversizedReplyIsRejectedWithoutDecoding() {
        status = 200;
        body = new byte[HttpTrackerClient.MAX_RESPONSE_BYTES + 1];
        assertThrows(TrackerException.class, () -> client().announce(request(AnnounceEvent.NONE)));
    }

    @Test
    void doesNotOfferHttp2UpgradeBecauseTrackersRejectIt() throws IOException {
        // The JDK client offers an h2c upgrade by default. A live tracker answers 400 to that.
        respondWith(Map.of("interval", new BInteger(60), "peers", new BString(new byte[0])));

        client().announce(request(AnnounceEvent.NONE));

        assertFalse(sawUpgradeHeader);
    }

    @Test
    void rejectsNonHttpTrackerUrl() {
        assertThrows(IllegalArgumentException.class,
                () -> new HttpTrackerClient(URI.create("udp://tracker.example.test:6969")));
    }

    private HttpTrackerClient client() {
        return new HttpTrackerClient(URI.create(baseUrl + "/announce"));
    }

    private static AnnounceRequest request(AnnounceEvent event) {
        return new AnnounceRequest(INFO_HASH, PEER_ID, 6881, 0, 0, 1000, event, 50);
    }

    private void respondWith(Map<String, BValue> reply) {
        status = 200;
        body = Bencode.encode(new BDict(reply));
    }

    private void handle(HttpExchange exchange) throws IOException {
        lastQuery = parseQuery(exchange.getRequestURI().getRawQuery());
        sawUpgradeHeader = exchange.getRequestHeaders().containsKey("Upgrade");
        byte[] reply = body;
        exchange.sendResponseHeaders(status, reply.length == 0 ? -1 : reply.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(reply);
        }
    }

    private static InetSocketAddress address(byte[] ip, int port) {
        try {
            return new InetSocketAddress(InetAddress.getByAddress(ip), port);
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /** Parses a raw query string, percent-decoding each value back to bytes. */
    private static Map<String, byte[]> parseQuery(String rawQuery) {
        Map<String, byte[]> params = new HashMap<>();
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            params.put(pair.substring(0, eq), percentDecode(pair.substring(eq + 1)));
        }
        return params;
    }

    private static byte[] percentDecode(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < text.length(); ) {
            char c = text.charAt(i);
            if (c == '%') {
                out.write(Integer.parseInt(text.substring(i + 1, i + 3), 16));
                i += 3;
            } else {
                out.write(c);
                i++;
            }
        }
        return out.toByteArray();
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
