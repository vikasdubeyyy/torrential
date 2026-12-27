package com.vikasdubey.torrential.tracker;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** A BEP 15 tracker on loopback. Its behaviour can be switched to refusal or silence. */
final class FakeUdpTracker implements AutoCloseable {

    enum Mode { NORMAL, REFUSE, SILENT }

    private static final int ACTION_CONNECT = 0;
    private static final int ACTION_ANNOUNCE = 1;
    private static final int ACTION_ERROR = 3;

    private final DatagramSocket socket;
    private final Set<Long> issued = ConcurrentHashMap.newKeySet();
    private final Random random = new Random();
    private final AtomicInteger connects = new AtomicInteger();
    private final AtomicInteger announces = new AtomicInteger();
    private volatile Mode mode = Mode.NORMAL;

    FakeUdpTracker() throws IOException {
        socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(this::loop);
    }

    void setMode(Mode mode) {
        this.mode = mode;
    }

    int connects() {
        return connects.get();
    }

    int announces() {
        return announces.get();
    }

    String announceUrl() {
        return "udp://127.0.0.1:" + socket.getLocalPort();
    }

    private void loop() {
        byte[] buffer = new byte[2048];
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (IOException closed) {
                return;
            }
            ByteBuffer request = ByteBuffer.wrap(buffer, 0, packet.getLength());
            byte[] reply = respond(request);
            if (reply != null) {
                try {
                    socket.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
                } catch (IOException ignored) {
                    // The client has gone away.
                }
            }
        }
    }

    private byte[] respond(ByteBuffer request) {
        if (mode == Mode.SILENT) {
            return null;
        }
        if (mode == Mode.REFUSE) {
            return error(request.getInt(12), "torrent not registered");
        }
        if (request.getLong(0) == UdpTrackerClient.PROTOCOL_ID && request.getInt(8) == ACTION_CONNECT) {
            connects.incrementAndGet();
            long connectionId = random.nextLong();
            issued.add(connectionId);
            return ByteBuffer.allocate(16).putInt(ACTION_CONNECT).putInt(request.getInt(12)).putLong(connectionId).array();
        }
        if (request.getInt(8) == ACTION_ANNOUNCE && request.remaining() >= 98) {
            long connectionId = request.getLong(0);
            if (!issued.contains(connectionId)) {
                return error(request.getInt(12), "unknown connection id");
            }
            announces.incrementAndGet();
            return ByteBuffer.allocate(20 + 6)
                    .putInt(ACTION_ANNOUNCE)
                    .putInt(request.getInt(12))
                    .putInt(1800)
                    .putInt(2)
                    .putInt(3)
                    .put(new byte[] {127, 0, 0, 1})
                    .putShort((short) 6881)
                    .array();
        }
        return null;
    }

    private static byte[] error(int transactionId, String message) {
        byte[] text = message.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(8 + text.length).putInt(ACTION_ERROR).putInt(transactionId).put(text).array();
    }

    @Override
    public void close() {
        socket.close();
    }

    static InetSocketAddress localhost(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }
}
