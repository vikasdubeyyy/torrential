package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the real connection code against a fake peer on loopback. */
class PeerConnectionTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Sha1Hash INFO_HASH = Sha1Hash.of("torrential handshake test".getBytes(StandardCharsets.US_ASCII));
    private static final Sha1Hash OTHER_HASH = Sha1Hash.of("some other torrent".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId OUR_ID = new PeerId("-TR0001-111111111111".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId THEIR_ID = new PeerId("-XX0001-222222222222".getBytes(StandardCharsets.US_ASCII));

    private ServerSocket server;
    private ExecutorService fakePeers;

    @BeforeEach
    void startFakePeerServer() throws IOException {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        fakePeers = Executors.newVirtualThreadPerTaskExecutor();
    }

    @AfterEach
    void stopFakePeerServer() throws IOException {
        server.close();
        fakePeers.close();
    }

    @Test
    void handshakeSucceedsAndExposesRemoteIdentity() throws Exception {
        Future<byte[]> received = fakePeer((socket, handshake) ->
                write(socket, Handshake.of(INFO_HASH, THEIR_ID).encode()));

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT)) {
            assertEquals(Handshake.of(INFO_HASH, THEIR_ID), connection.remoteHandshake());
        }
        assertEquals(Handshake.of(INFO_HASH, OUR_ID), Handshake.decode(received.get(5, TimeUnit.SECONDS)));
    }

    @Test
    void bytesSentRightAfterTheHandshakeAreNotLost() throws Exception {
        // A real peer usually sends its bitfield immediately, so these bytes may already be buffered.
        fakePeer((socket, handshake) -> {
            byte[] reply = Handshake.of(INFO_HASH, THEIR_ID).encode();
            byte[] bitfieldMessage = {0, 0, 0, 2, 5, (byte) 0xC0};
            write(socket, concat(reply, bitfieldMessage));
        });

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT)) {
            assertEquals(new PeerMessage.Bitfield(new byte[] {(byte) 0xC0}), connection.receive());
        }
    }

    @Test
    void sendWritesTheFramedMessageToThePeer() throws Exception {
        // After the handshake, the fake peer reads interested (5 bytes) and request (17 bytes).
        Future<byte[]> afterHandshake = fakePeers.submit(() -> {
            try (Socket socket = server.accept()) {
                socket.getInputStream().readNBytes(Handshake.LENGTH);
                write(socket, Handshake.of(INFO_HASH, THEIR_ID).encode());
                return socket.getInputStream().readNBytes(22);
            }
        });

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT)) {
            connection.send(new PeerMessage.Interested());
            connection.send(new PeerMessage.Request(4, 0, 16384));
        }

        assertArrayEquals(
                new byte[] {0, 0, 0, 1, 2,
                    0, 0, 0, 13, 6, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 64, 0},
                afterHandshake.get(5, TimeUnit.SECONDS));
    }

    @Test
    void quietPeerAfterHandshakeIsNotDroppedAtHandshakeTimeout() throws Exception {
        // The handshake timeout is 300 ms, but the peer waits 800 ms before its first message.
        fakePeers.submit(() -> {
            try (Socket socket = server.accept()) {
                socket.getInputStream().readNBytes(Handshake.LENGTH);
                write(socket, Handshake.of(INFO_HASH, THEIR_ID).encode());
                Thread.sleep(800);
                write(socket, new byte[] {0, 0, 0, 0});
                return null;
            }
        });

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, Duration.ofMillis(300))) {
            assertEquals(new PeerMessage.KeepAlive(), connection.receive());
        }
    }

    @Test
    void reportsExtensionProtocolSupport() throws Exception {
        long extensionBit = 0x10L << 16;
        fakePeer((socket, handshake) ->
                write(socket, new Handshake(extensionBit, INFO_HASH, THEIR_ID).encode()));

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT)) {
            assertTrue(connection.remoteHandshake().supportsExtensionProtocol());
        }
    }

    @Test
    void rejectsPeerServingAnotherTorrent() throws Exception {
        fakePeer((socket, handshake) -> write(socket, Handshake.of(OTHER_HASH, THEIR_ID).encode()));

        assertThrows(ProtocolException.class, () -> PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT));
    }

    @Test
    void rejectsPeerThatSpeaksAnotherProtocol() throws Exception {
        fakePeer((socket, handshake) -> {
            byte[] reply = Handshake.of(INFO_HASH, THEIR_ID).encode();
            reply[1] = 'X';
            write(socket, reply);
        });

        assertThrows(ProtocolException.class, () -> PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT));
    }

    @Test
    void rejectsConnectionToOurselves() throws Exception {
        fakePeer((socket, handshake) -> write(socket, Handshake.of(INFO_HASH, OUR_ID).encode()));

        ProtocolException e = assertThrows(ProtocolException.class,
                () -> PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT));
        assertTrue(e.getMessage().contains("ourselves"), e.getMessage());
    }

    @Test
    void peerClosingEarlyIsAnEofError() throws Exception {
        fakePeer((socket, handshake) -> write(socket, new byte[10]));

        EOFException e = assertThrows(EOFException.class,
                () -> PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT));
        assertTrue(e.getMessage().contains("handshake"), e.getMessage());
    }

    @Test
    void silentPeerTimesOut() throws Exception {
        fakePeer((socket, handshake) -> socket.getInputStream().read()); // hold the socket open, send nothing

        assertThrows(SocketTimeoutException.class,
                () -> PeerConnection.open(address(), INFO_HASH, OUR_ID, Duration.ofMillis(300)));
    }

    @Test
    void nothingListeningIsAConnectError() throws Exception {
        InetSocketAddress closed = address();
        server.close();

        assertThrows(ConnectException.class, () -> PeerConnection.open(closed, INFO_HASH, OUR_ID, TIMEOUT));
    }

    @Test
    void receiveWithWaitReturnsNullWhenThePeerIsSilent() throws Exception {
        fakePeers.submit(() -> {
            try (Socket socket = server.accept()) {
                socket.getInputStream().readNBytes(Handshake.LENGTH);
                write(socket, Handshake.of(INFO_HASH, THEIR_ID).encode());
                Thread.sleep(600);
                write(socket, new byte[] {0, 0, 0, 1, 1});
                return null;
            }
        });

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT)) {
            assertNull(connection.receive(Duration.ofMillis(100)));
            assertEquals(new PeerMessage.Unchoke(), connection.receive(Duration.ofSeconds(5)));
        }
    }

    @Test
    void aFrameSplitByAPauseIsNotCutInHalf() throws Exception {
        // The first length byte arrives at once and the rest 400 ms later. A 100 ms wait must
        // still return the whole frame. Giving up mid-frame would desynchronize the stream.
        fakePeers.submit(() -> {
            try (Socket socket = server.accept()) {
                socket.getInputStream().readNBytes(Handshake.LENGTH);
                write(socket, Handshake.of(INFO_HASH, THEIR_ID).encode());
                write(socket, new byte[] {0});
                Thread.sleep(400);
                write(socket, new byte[] {0, 0, 1, 1});
                return null;
            }
        });

        try (PeerConnection connection = PeerConnection.open(address(), INFO_HASH, OUR_ID, TIMEOUT)) {
            assertEquals(new PeerMessage.Unchoke(), connection.receive(Duration.ofMillis(100)));
        }
    }

    private InetSocketAddress address() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
    }

    /** Behaviour of the fake peer after it has read our handshake. */
    private interface PeerBehaviour {
        void run(Socket socket, byte[] ourHandshake) throws IOException;
    }

    /** Accepts one connection, reads our 68-byte handshake, then runs {@code behaviour}. */
    private Future<byte[]> fakePeer(PeerBehaviour behaviour) {
        return fakePeers.submit(() -> {
            try (Socket socket = server.accept()) {
                byte[] ours = socket.getInputStream().readNBytes(Handshake.LENGTH);
                behaviour.run(socket, ours);
                return ours;
            }
        });
    }

    private static void write(Socket socket, byte[] data) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(data);
        out.flush();
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
