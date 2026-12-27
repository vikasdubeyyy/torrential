package com.vikasdubey.torrential.tracker;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Random;

/**
 * Announces to a UDP tracker (BEP 15). Each announce is a connect round trip, which yields a
 * connection ID, followed by the announce itself.
 *
 * <p>Every request is sent again, with a doubled wait up to {@link #MAX_ATTEMPT_WAIT}, if no reply
 * arrives. Replies whose
 * transaction ID does not match are ignored. A connection ID is reused for a minute, as the spec
 * allows.
 */
public final class UdpTrackerClient implements TrackerClient {

    /** The magic number that identifies a connect request. */
    static final long PROTOCOL_ID = 0x41727101980L;

    private static final int ACTION_CONNECT = 0;
    private static final int ACTION_ANNOUNCE = 1;
    private static final int ACTION_ERROR = 3;

    private static final Duration CONNECTION_LIFETIME = Duration.ofMinutes(1);
    private static final int MAX_PACKET = 16 * 1024;
    private static final Duration DEFAULT_BASE_TIMEOUT = Duration.ofSeconds(5);
    private static final int DEFAULT_ATTEMPTS = 3;

    /**
     * The longest one attempt waits for a reply. BEP 15 would keep doubling, which lets a dead
     * tracker hold an announce for minutes. A cap keeps the whole exchange under about 20 seconds.
     */
    static final Duration MAX_ATTEMPT_WAIT = Duration.ofSeconds(8);

    private final InetSocketAddress tracker;
    private final Duration baseTimeout;
    private final int attempts;
    private final Random random = new Random();
    private long connectionId;
    /** When {@link #connectionId} was obtained, or 0 if we have none yet. */
    private long connectionMillis;

    /**
     * @throws IllegalArgumentException if the URL is not a udp URL with a port
     */
    public UdpTrackerClient(URI announceUri) {
        this(announceUri, DEFAULT_BASE_TIMEOUT, DEFAULT_ATTEMPTS);
    }

    /**
     * @param baseTimeout how long to wait for the first reply. Each retry waits twice as long, up to {@link #MAX_ATTEMPT_WAIT}.
     * @param attempts how many times a request is sent before giving up
     */
    UdpTrackerClient(URI announceUri, Duration baseTimeout, int attempts) {
        if (!"udp".equalsIgnoreCase(announceUri.getScheme()) || announceUri.getPort() < 0) {
            throw new IllegalArgumentException("not a udp tracker URL with a port: " + announceUri);
        }
        this.tracker = new InetSocketAddress(announceUri.getHost(), announceUri.getPort());
        this.baseTimeout = baseTimeout;
        this.attempts = attempts;
    }

    @Override
    public AnnounceResponse announce(AnnounceRequest request) throws IOException {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(tracker);
            long connection = connection(socket);
            int transactionId = random.nextInt();

            ByteBuffer packet = ByteBuffer.allocate(98);
            packet.putLong(connection).putInt(ACTION_ANNOUNCE).putInt(transactionId)
                    .put(request.infoHash().bytes())
                    .put(request.peerId().bytes())
                    .putLong(request.downloaded())
                    .putLong(request.left())
                    .putLong(request.uploaded())
                    .putInt(eventCode(request.event()))
                    .putInt(0)                         // our IP: let the tracker use the packet's source
                    .putInt(random.nextInt())          // key: lets the tracker recognise us across IP changes
                    .putInt(request.numWant())
                    .putShort((short) request.port());

            ByteBuffer reply = transact(socket, packet.array(), transactionId, ACTION_ANNOUNCE);
            if (reply.remaining() < 12) {
                throw new TrackerException("udp tracker announce reply is too short");
            }
            int interval = reply.getInt();
            long leechers = Integer.toUnsignedLong(reply.getInt());
            long seeders = Integer.toUnsignedLong(reply.getInt());
            byte[] peerBytes = new byte[reply.remaining()];
            reply.get(peerBytes);
            return new AnnounceResponse(
                    interval,
                    CompactPeers.parse(peerBytes, CompactPeers.IPV4_ADDRESS_LENGTH),
                    (int) Math.min(seeders, Integer.MAX_VALUE),
                    (int) Math.min(leechers, Integer.MAX_VALUE),
                    null);
        }
    }

    /** Returns a connection ID, reusing the last one while it is still fresh. */
    private long connection(DatagramSocket socket) throws IOException {
        long now = System.currentTimeMillis();
        if (connectionMillis != 0 && now - connectionMillis < CONNECTION_LIFETIME.toMillis()) {
            return connectionId;
        }
        int transactionId = random.nextInt();
        ByteBuffer packet = ByteBuffer.allocate(16).putLong(PROTOCOL_ID).putInt(ACTION_CONNECT).putInt(transactionId);
        ByteBuffer reply = transact(socket, packet.array(), transactionId, ACTION_CONNECT);
        if (reply.remaining() < 8) {
            throw new TrackerException("udp tracker connect reply is too short");
        }
        connectionId = reply.getLong();
        connectionMillis = now;
        return connectionId;
    }

    /**
     * Sends a request and returns the reply body, which is everything after the action and
     * transaction ID. Waits and resends with doubling timeouts.
     */
    private ByteBuffer transact(DatagramSocket socket, byte[] request, int transactionId, int expectedAction)
            throws IOException {
        byte[] buffer = new byte[MAX_PACKET];
        for (int attempt = 0; attempt < attempts; attempt++) {
            socket.send(new DatagramPacket(request, request.length));
            Duration wait = waitFor(baseTimeout, attempt);
            socket.setSoTimeout(Math.toIntExact(wait.toMillis()));
            long deadline = System.nanoTime() + wait.toNanos();
            while (true) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException timedOut) {
                    break;
                }
                ByteBuffer reply = ByteBuffer.wrap(buffer, 0, packet.getLength());
                if (reply.remaining() < 8 || reply.getInt(4) != transactionId) {
                    if (System.nanoTime() > deadline) {
                        break;
                    }
                    continue;
                }
                int action = reply.getInt(0);
                if (action == ACTION_ERROR) {
                    reply.position(8);
                    byte[] message = new byte[reply.remaining()];
                    reply.get(message);
                    throw new TrackerException("udp tracker error: "
                            + new String(message, StandardCharsets.UTF_8));
                }
                if (action != expectedAction) {
                    throw new TrackerException("udp tracker replied with action " + action
                            + " to a request for action " + expectedAction);
                }
                reply.position(8);
                return reply.slice();
            }
        }
        throw new IOException("no reply from udp tracker " + tracker + " after " + attempts + " attempts");
    }

    /**
     * How long attempt {@code attempt} (counting from 0) waits for a reply: the base timeout,
     * doubled for each earlier attempt, but never more than {@link #MAX_ATTEMPT_WAIT}.
     */
    static Duration waitFor(Duration baseTimeout, int attempt) {
        if (attempt >= 16) {
            return MAX_ATTEMPT_WAIT;
        }
        Duration doubled = baseTimeout.multipliedBy(1L << attempt);
        return doubled.compareTo(MAX_ATTEMPT_WAIT) > 0 ? MAX_ATTEMPT_WAIT : doubled;
    }

    private static int eventCode(AnnounceEvent event) {
        return switch (event) {
            case NONE -> 0;
            case COMPLETED -> 1;
            case STARTED -> 2;
            case STOPPED -> 3;
        };
    }
}
