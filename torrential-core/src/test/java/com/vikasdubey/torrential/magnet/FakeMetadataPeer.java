package com.vikasdubey.torrential.magnet;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.Handshake;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A peer on loopback that serves a torrent's info dictionary (BEP 9). It can refuse requests,
 * corrupt the data, or lack extension support, so tests can exercise each failure.
 */
final class FakeMetadataPeer implements AutoCloseable {

    enum Behaviour { GOOD, REJECT, CORRUPT, NO_EXTENSION }

    /** The ID this peer uses for ut_metadata. Our requests must use it. */
    static final int PEER_METADATA_ID = 7;

    private static final PeerId PEER_ID = new PeerId("-XX0001-424242424242".getBytes(StandardCharsets.US_ASCII));

    private final ServerSocket server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

    FakeMetadataPeer(Sha1Hash infoHash, byte[] info, Behaviour behaviour) throws IOException {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        threads.submit(() -> {
            try (Socket socket = server.accept()) {
                serve(socket, infoHash, info, behaviour);
            } catch (IOException endOfSession) {
                // The client hangs up when it has what it needs, or when it gives up. Either is fine here.
            }
            return null;
        });
    }

    InetSocketAddress address() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
    }

    private static void serve(Socket socket, Sha1Hash infoHash, byte[] info, Behaviour behaviour) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        OutputStream out = socket.getOutputStream();
        in.readFully(new byte[Handshake.LENGTH]);

        Handshake reply = behaviour == Behaviour.NO_EXTENSION
                ? Handshake.of(infoHash, PEER_ID)
                : Handshake.withExtensionProtocol(infoHash, PEER_ID);
        write(out, reply.encode());
        if (behaviour == Behaviour.NO_EXTENSION) {
            return;
        }

        BDict theirs = new BDict(Map.of(
                "m", new BDict(Map.of("ut_metadata", new BInteger(PEER_METADATA_ID))),
                "metadata_size", new BInteger(info.length)));
        write(out, extended(0, Bencode.encode(theirs)));

        int ourId = -1;
        while (true) {
            int length = in.readInt();
            int id = in.readUnsignedByte();
            byte[] payload = new byte[length - 1];
            in.readFully(payload);
            if (id != 20) {
                continue;
            }
            int extendedId = payload[0] & 0xFF;
            byte[] body = new byte[payload.length - 1];
            System.arraycopy(payload, 1, body, 0, body.length);

            if (extendedId == 0) {
                BDict ours = (BDict) Bencode.decode(body);
                BDict supported = (BDict) ours.entries().get("m");
                ourId = (int) ((BInteger) supported.entries().get("ut_metadata")).value();
            } else if (extendedId == PEER_METADATA_ID) {
                answer(out, ourId, info, behaviour, Bencode.decodePrefix(body));
            }
        }
    }

    private static void answer(OutputStream out, int ourId, byte[] info, Behaviour behaviour,
            Bencode.Prefix request) throws IOException {
        BDict dict = (BDict) request.value();
        int piece = (int) ((BInteger) dict.entries().get("piece")).value();
        if (behaviour == Behaviour.REJECT) {
            write(out, extended(ourId, Bencode.encode(new BDict(Map.of(
                    "msg_type", new BInteger(2),
                    "piece", new BInteger(piece))))));
            return;
        }
        int start = piece * MetadataFetcher.PIECE_SIZE;
        int length = MetadataFetcher.expectedPieceSize(info.length, piece);
        byte[] data = new byte[length];
        System.arraycopy(info, start, data, 0, length);
        if (behaviour == Behaviour.CORRUPT) {
            data[0] ^= (byte) 0xFF;
        }
        byte[] header = Bencode.encode(new BDict(Map.of(
                "msg_type", new BInteger(1),
                "piece", new BInteger(piece),
                "total_size", new BInteger(info.length))));
        ByteBuffer body = ByteBuffer.allocate(header.length + data.length).put(header).put(data);
        write(out, extended(ourId, body.array()));
    }

    /** A BEP 10 extension message: length, ID 20, the extension ID, then the body. */
    private static byte[] extended(int extendedId, byte[] body) {
        // The ID comes from the other side of the socket, and the wire format has one byte for it.
        if (extendedId < 0 || extendedId > 0xFF) {
            throw new IllegalArgumentException("extension ID does not fit in a byte: " + extendedId);
        }
        return ByteBuffer.allocate(4 + 1 + 1 + body.length)
                .putInt(2 + body.length)
                .put((byte) 20)
                .put((byte) extendedId)
                .put(body)
                .array();
    }

    private static void write(OutputStream out, byte[] bytes) throws IOException {
        out.write(bytes);
        out.flush();
    }

    @Override
    public void close() throws IOException {
        server.close();
        threads.close();
    }
}
