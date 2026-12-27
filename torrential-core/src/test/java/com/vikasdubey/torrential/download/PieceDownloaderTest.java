package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.Handshake;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Downloads pieces from a scripted fake peer on loopback. */
class PieceDownloaderTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final PeerId OUR_ID = new PeerId("-TR0001-111111111111".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId THEIR_ID = new PeerId("-XX0001-222222222222".getBytes(StandardCharsets.US_ASCII));

    /** Has pieces 0, 1, and 2 of the three-piece fixture. */
    private static final byte[] ALL_PIECES = {(byte) 0xE0};
    private static final byte[] PIECE_ZERO_ONLY = {(byte) 0x80};

    private ServerSocket server;
    private ExecutorService fakePeers;
    private Torrent torrent;
    private FileLayout layout;

    @BeforeEach
    void setUp() throws IOException {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        fakePeers = Executors.newVirtualThreadPerTaskExecutor();
        torrent = Torrents.load(Torrents.MULTI);
        layout = FileLayout.of(torrent.info());
    }

    @AfterEach
    void tearDown() throws IOException {
        server.close();
        fakePeers.close();
    }

    /** What the fake peer does after the handshake. */
    private interface Script {
        void run(DataInputStream in, OutputStream out) throws IOException;
    }

    @Test
    void downloadsAndVerifiesAPiece() throws IOException {
        byte[] piece = downloadPiece((in, out) -> {
            sendBitfieldAndUnchoke(in, out, ALL_PIECES);
            serveOneBlock(in, out, false);
        }, 1, TIMEOUT);

        assertArrayEquals(Torrents.slice(Torrents.multiFilePayload(), 16, 16), piece);
    }

    @Test
    void everyPieceDownloadsAndWritesExactFiles(@TempDir Path tmp) throws IOException {
        PieceStore writer = new PieceStore(layout, tmp);
        for (int piece = 0; piece < layout.pieceCount(); piece++) {
            byte[] bytes = downloadPiece((in, out) -> {
                sendBitfieldAndUnchoke(in, out, ALL_PIECES);
                serveOneBlock(in, out, false);
            }, piece, TIMEOUT);
            writer.write(piece, bytes);
        }

        Path root = tmp.resolve(Torrents.multiFileName());
        byte[] payload = Torrents.multiFilePayload();
        assertArrayEquals(Torrents.slice(payload, 0, 10), Files.readAllBytes(root.resolve("readme.txt")));
        assertArrayEquals(Torrents.slice(payload, 10, 25), Files.readAllBytes(root.resolve("dir/data.bin")));
        assertArrayEquals(Torrents.slice(payload, 35, 5), Files.readAllBytes(root.resolve("dir/sub/last.txt")));
    }

    @Test
    void corruptDataIsRejected() {
        DownloadException e = assertThrows(DownloadException.class, () -> downloadPiece((in, out) -> {
            sendBitfieldAndUnchoke(in, out, ALL_PIECES);
            serveOneBlock(in, out, true);
        }, 1, TIMEOUT));

        assertTrue(e.getMessage().contains("hash"), e.getMessage());
    }

    @Test
    void chokeBeforeTheDataArrivesFailsTheDownload() {
        DownloadException e = assertThrows(DownloadException.class, () -> downloadPiece((in, out) -> {
            sendBitfieldAndUnchoke(in, out, ALL_PIECES);
            read(in);                 // the request
            send(out, frame(0, new byte[0]));  // choke
        }, 1, TIMEOUT));

        assertTrue(e.getMessage().contains("choked"), e.getMessage());
    }

    @Test
    void peerWithoutThePieceIsNotAskedForIt() {
        // The peer only has piece 0, so piece 1 never becomes requestable and the download times out.
        assertThrows(DownloadException.class, () -> downloadPiece((in, out) -> {
            sendBitfieldAndUnchoke(in, out, PIECE_ZERO_ONLY);
            in.read();  // stay open until the downloader gives up
        }, 1, Duration.ofMillis(400)));
    }

    @Test
    void keepAliveAndHaveBeforeUnchokeAreTolerated() throws IOException {
        byte[] piece = downloadPiece((in, out) -> {
            send(out, frame(5, new byte[] {0}));  // an empty bitfield
            read(in);                             // interested
            send(out, new byte[] {0, 0, 0, 0});   // keep-alive
            send(out, frame(4, ByteBuffer.allocate(4).putInt(1).array()));  // have piece 1
            send(out, frame(1, new byte[0]));     // unchoke
            serveOneBlock(in, out, false);
        }, 1, TIMEOUT);

        assertArrayEquals(Torrents.slice(Torrents.multiFilePayload(), 16, 16), piece);
    }

    @Test
    void bitfieldOfTheWrongLengthIsRejected() {
        DownloadException e = assertThrows(DownloadException.class, () -> downloadPiece((in, out) -> {
            send(out, frame(5, new byte[] {(byte) 0xFF, (byte) 0xFF}));
            in.read();
        }, 1, TIMEOUT));

        assertTrue(e.getMessage().contains("bitfield"), e.getMessage());
    }

    private byte[] downloadPiece(Script script, int pieceIndex, Duration timeout) throws IOException {
        startFakePeer(script);
        try (PeerConnection peer = PeerConnection.open(address(), torrent.infoHash(), OUR_ID, TIMEOUT)) {
            return PieceDownloader.download(peer, layout, pieceIndex, timeout);
        }
    }

    private void startFakePeer(Script script) {
        fakePeers.submit(() -> {
            try (Socket socket = server.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                in.readFully(new byte[Handshake.LENGTH]);
                send(out, Handshake.of(torrent.infoHash(), THEIR_ID).encode());
                script.run(in, out);
            } catch (IOException expectedWhenTheDownloaderHangsUp) {
                // The downloader closes the socket on failure. That is the expected end of the script.
            }
            return null;
        });
    }

    private InetSocketAddress address() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
    }

    /** Sends a bitfield, reads our interested message, then unchokes us. */
    private static void sendBitfieldAndUnchoke(DataInputStream in, OutputStream out, byte[] bitfield) throws IOException {
        send(out, frame(5, bitfield));
        read(in);
        send(out, frame(1, new byte[0]));
    }

    /** Reads one request and answers it with the matching bytes, or corrupted bytes if asked. */
    private void serveOneBlock(DataInputStream in, OutputStream out, boolean corrupt) throws IOException {
        Frame request = read(in);
        ByteBuffer fields = ByteBuffer.wrap(request.payload());
        int index = fields.getInt();
        int begin = fields.getInt();
        int length = fields.getInt();

        byte[] block = Torrents.slice(Torrents.multiFilePayload(), (int) layout.pieceOffset(index) + begin, length);
        if (corrupt) {
            block[0] ^= (byte) 0xFF;
        }
        ByteBuffer piece = ByteBuffer.allocate(8 + block.length).putInt(index).putInt(begin).put(block);
        send(out, frame(7, piece.array()));
    }

    private record Frame(int id, byte[] payload) {}

    private static Frame read(DataInputStream in) throws IOException {
        int length = in.readInt();
        int id = in.readUnsignedByte();
        byte[] payload = new byte[length - 1];
        in.readFully(payload);
        return new Frame(id, payload);
    }

    /** A message with a length prefix, so it can be read the way a peer would read it. */
    private static byte[] frame(int id, byte[] payload) {
        return ByteBuffer.allocate(5 + payload.length).putInt(1 + payload.length).put((byte) id).put(payload).array();
    }

    private static void send(OutputStream out, byte[] bytes) throws IOException {
        out.write(bytes);
        out.flush();
    }
}
