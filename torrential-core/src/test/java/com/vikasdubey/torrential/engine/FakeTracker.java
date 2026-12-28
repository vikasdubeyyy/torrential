package com.vikasdubey.torrential.engine;

import com.sun.net.httpserver.HttpServer;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A tracker on loopback. Every announce gets the same peer list, which is set by the test, and
 * each announce's event is recorded. Event is "none" for periodic announces.
 */
final class FakeTracker implements AutoCloseable {

    private static final Pattern EVENT = Pattern.compile("[?&]event=(\\w+)");

    private final HttpServer server;
    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
    private volatile List<InetSocketAddress> peers = List.of();
    private volatile long stoppedDelayMillis;

    FakeTracker() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/announce", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            Matcher event = EVENT.matcher("?" + query);
            String seen = event.find() ? event.group(1) : "none";
            events.add(seen);
            if (seen.equals("stopped") && stoppedDelayMillis > 0) {
                try {
                    Thread.sleep(stoppedDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            byte[] reply = Bencode.encode(new BDict(Map.of(
                    "interval", new BInteger(60),
                    "peers", new BString(compact(peers)))));
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        });
        server.start();
    }

    /** The announce URL to put in a test torrent, or to pass to a session. */
    String announceUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/announce";
    }

    void setPeers(List<InetSocketAddress> peers) {
        this.peers = List.copyOf(peers);
    }

    /** Makes the tracker slow to answer a goodbye. */
    void delayStopped(long millis) {
        this.stoppedDelayMillis = millis;
    }

    /** Every event seen, in order: started, completed, stopped, or none for periodic announces. */
    List<String> events() {
        return new ArrayList<>(events);
    }

    private static byte[] compact(List<InetSocketAddress> peers) {
        byte[] out = new byte[peers.size() * 6];
        for (int i = 0; i < peers.size(); i++) {
            byte[] address = peers.get(i).getAddress().getAddress();
            int port = peers.get(i).getPort();
            System.arraycopy(address, 0, out, i * 6, 4);
            out[i * 6 + 4] = (byte) (port >> 8);
            out[i * 6 + 5] = (byte) port;
        }
        return out;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
