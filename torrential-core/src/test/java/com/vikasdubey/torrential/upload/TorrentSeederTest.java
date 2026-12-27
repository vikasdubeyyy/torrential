package com.vikasdubey.torrential.upload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.download.PeerExchange;
import com.vikasdubey.torrential.download.PieceStore;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.peer.PeerMessage;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the seeder on loopback with real sockets, and talks to it as a downloading peer would. */
class TorrentSeederTest {

    private static final int PIECE_LENGTH = 16384;
    private static final int PIECES = 4;
    private static final Duration ROUND = Duration.ofMillis(50);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final PeerId SEEDER_ID = new PeerId("-TR0001-555555555555".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId CLIENT_ID = new PeerId("-XX0001-666666666666".getBytes(StandardCharsets.US_ASCII));

    @TempDir
    Path tmp;

    private Torrent torrent;
    private byte[] payload;
    private TorrentSeeder seeder;
    private ServerSocket server;

    @BeforeEach
    void setUp() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            torrent = TorrentParser.parse(in.readAllBytes());
        }
        payload = new byte[50000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        Files.write(tmp.resolve(torrent.info().name()), payload);
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (seeder != null) {
            seeder.close();
        }
    }

    private void startSeeder(BitSet have) {
        seeder = new TorrentSeeder(torrent, new PieceStore(FileLayout.of(torrent.info()), tmp), SEEDER_ID,
                new PeerLedger(), have, ROUND);
        seeder.start(server);
    }

    private BitSet allPieces() {
        BitSet all = new BitSet();
        all.set(0, PIECES);
        return all;
    }

    private PeerConnection connect() throws IOException {
        return PeerConnection.open(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
                torrent.infoHash(), CLIENT_ID, TIMEOUT);
    }

    @Test
    void sendsBitfieldThenServesBlocksOnceUnchoked() throws Exception {
        startSeeder(allPieces());

        try (PeerConnection peer = connect()) {
            assertEquals(new PeerMessage.Bitfield(new byte[] {(byte) 0xF0}), peer.receive());
            peer.send(new PeerMessage.Interested());

            assertEquals(new PeerMessage.Unchoke(), nextOfType(peer, PeerMessage.Unchoke.class));
            peer.send(new PeerMessage.Request(1, 0, PIECE_LENGTH));

            PeerMessage.Piece piece = (PeerMessage.Piece) nextOfType(peer, PeerMessage.Piece.class);
            assertEquals(1, piece.pieceIndex());
            assertArrayEquals(slice(PIECE_LENGTH, PIECE_LENGTH), piece.block());
        }
    }

    @Test
    void choksAPeerThatHasNotAskedForData() throws Exception {
        startSeeder(allPieces());

        try (PeerConnection peer = connect()) {
            peer.receive();                         // bitfield
            // Request without saying we are interested. The seeder never unchokes such a peer.
            peer.send(new PeerMessage.Request(0, 0, PIECE_LENGTH));

            assertNull(peer.receive(Duration.ofMillis(400)));
        }
    }

    @Test
    void ignoresRequestsThatAreOutOfRangeOrMisaligned() throws Exception {
        startSeeder(allPieces());

        try (PeerConnection peer = connect()) {
            peer.receive();
            peer.send(new PeerMessage.Interested());
            nextOfType(peer, PeerMessage.Unchoke.class);

            peer.send(new PeerMessage.Request(0, 100, PIECE_LENGTH));          // not block-aligned
            peer.send(new PeerMessage.Request(0, 0, PIECE_LENGTH + 1));        // longer than a block
            peer.send(new PeerMessage.Request(9, 0, 16));                      // no such piece
            peer.send(new PeerMessage.Request(3, 0, 16384));                   // runs past the last piece

            assertNull(peer.receive(Duration.ofMillis(400)));
        }
    }

    @Test
    void announcesNewPiecesToConnectedPeers() throws Exception {
        startSeeder(new BitSet());

        try (PeerConnection peer = connect()) {
            assertEquals(new PeerMessage.Bitfield(new byte[] {0}), peer.receive());

            seeder.pieceCompleted(2);

            assertEquals(new PeerMessage.Have(2), peer.receive(TIMEOUT));
        }
    }

    @Test
    void refusesAPeerForAnotherTorrent() throws Exception {
        startSeeder(allPieces());
        Sha1Hash other = Sha1Hash.of("some other torrent".getBytes(StandardCharsets.US_ASCII));

        assertThrows(IOException.class, () -> PeerConnection.open(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
                other, CLIENT_ID, TIMEOUT));
    }

    @Test
    void sharesKnownPeersWithAPeerThatExchangesPeers() throws Exception {
        startSeeder(allPieces());
        InetSocketAddress known = new InetSocketAddress("192.0.2.10", 6881);
        seeder.shareKnownPeersFrom(() -> List.of(known));

        try (PeerConnection peer = connectWithExtensions()) {
            peer.send(new PeerMessage.Extended(0, Bencode.encode(new BDict(Map.of(
                    "m", new BDict(Map.of("ut_pex", new BInteger(7))))))));

            PeerMessage.Extended exchange = nextExtended(peer, 7);
            assertEquals(List.of(known), PeerExchange.parse(exchange.payload()));
        }
    }

    @Test
    void doesNotSendPeerListsToAPeerThatDoesNotExchangePeers() throws Exception {
        startSeeder(allPieces());
        seeder.shareKnownPeersFrom(() -> List.of(new InetSocketAddress("192.0.2.10", 6881)));

        try (PeerConnection peer = connectWithExtensions()) {
            peer.send(new PeerMessage.Extended(0, Bencode.encode(new BDict(Map.of("m", new BDict(Map.of()))))));

            for (PeerMessage message = peer.receive(Duration.ofSeconds(1));
                    message != null;
                    message = peer.receive(Duration.ofSeconds(1))) {
                assertFalse(message instanceof PeerMessage.Extended e && e.extendedId() != 0,
                        "unexpected " + message);
            }
        }
    }

    private PeerConnection connectWithExtensions() throws IOException {
        return PeerConnection.open(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
                torrent.infoHash(), CLIENT_ID, TIMEOUT, true);
    }

    /** Reads messages until an extended message with the given ID arrives, ignoring the others. */
    private static PeerMessage.Extended nextExtended(PeerConnection peer, int extendedId) throws IOException {
        for (int received = 0; received < 50; received++) {
            PeerMessage message = peer.receive(TIMEOUT);
            if (message == null) {
                break;
            }
            if (message instanceof PeerMessage.Extended extended && extended.extendedId() == extendedId) {
                return extended;
            }
        }
        throw new AssertionError("no extended message " + extendedId + " arrived");
    }

    /** Reads messages until one of the given type arrives, ignoring the others. */
    private static PeerMessage nextOfType(PeerConnection peer, Class<? extends PeerMessage> type) throws IOException {
        for (int received = 0; received < 20; received++) {
            PeerMessage message = peer.receive(TIMEOUT);
            if (message == null) {
                break;
            }
            if (type.isInstance(message)) {
                return message;
            }
        }
        throw new AssertionError("no " + type.getSimpleName() + " arrived");
    }

    private byte[] slice(int start, int length) {
        byte[] out = new byte[length];
        System.arraycopy(payload, start, out, 0, length);
        return out;
    }
}
