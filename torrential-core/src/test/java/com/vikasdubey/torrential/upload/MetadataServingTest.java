package com.vikasdubey.torrential.upload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.download.PieceStore;
import com.vikasdubey.torrential.magnet.MetadataFetcher;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.peer.PeerMessage;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The seeder answers BEP 9 metadata requests, checked with the same fetcher a magnet link uses. */
class MetadataServingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final PeerId SEEDER_ID = new PeerId("-TR0001-717171717171".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId CLIENT_ID = new PeerId("-XX0001-727272727272".getBytes(StandardCharsets.US_ASCII));

    @TempDir
    Path tmp;

    private ServerSocket server;
    private TorrentSeeder seeder;

    @AfterEach
    void stop() throws IOException {
        if (seeder != null) {
            seeder.close();
        }
    }

    private static Torrent load(String name) throws IOException {
        try (InputStream in = MetadataServingTest.class.getResourceAsStream("/torrents/" + name)) {
            return TorrentParser.parse(in.readAllBytes());
        }
    }

    /** A seeder with no pieces: metadata does not depend on the data files. */
    private void startSeeder(Torrent torrent) throws IOException {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        seeder = new TorrentSeeder(torrent, new PieceStore(FileLayout.of(torrent.info()), tmp), SEEDER_ID,
                new PeerLedger(), new BitSet(), Duration.ofMillis(50));
        seeder.start(server);
    }

    private PeerConnection connect(Torrent torrent, boolean extensions) throws IOException {
        return PeerConnection.open(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
                torrent.infoHash(), CLIENT_ID, TIMEOUT, extensions);
    }

    @Test
    void theMagnetFetcherGetsTheWholeDebianInfoDictionaryFromTheSeeder() throws Exception {
        Torrent debian = load("debian-13.7.0-amd64-netinst.iso.torrent");
        startSeeder(debian);

        try (PeerConnection peer = connect(debian, true)) {
            byte[] info = MetadataFetcher.fetch(peer, debian.infoHash(), TIMEOUT);

            // 60 KB, so four metadata pieces. The fetcher has already checked the info-hash.
            assertArrayEquals(debian.infoDictionary(), info);
        }
    }

    @Test
    void aMetadataPieceBeyondTheDictionaryIsRejected() throws Exception {
        Torrent single = load("fixture-single.torrent");
        startSeeder(single);

        try (PeerConnection peer = connect(single, true)) {
            BDict reply = requestMetadata(peer, 9);

            assertEquals(2, ((BInteger) reply.entries().get("msg_type")).value(), "msg_type 2 is a reject");
        }
    }

    @Test
    void theSeederDoesNotOfferMetadataToAPeerThatLacksExtensions() throws Exception {
        Torrent single = load("fixture-single.torrent");
        startSeeder(single);

        try (PeerConnection peer = connect(single, false)) {
            assertEquals(new PeerMessage.Bitfield(new byte[] {0}), peer.receive(TIMEOUT));
            assertThrows(AssertionError.class, () -> nextExtended(peer, 1, Duration.ofMillis(300)),
                    "no extension message arrives for a plain peer");
        }
    }

    /**
     * Sends our handshake, then asks for one piece using the ID the seeder advertised. Returns
     * the decoded header of the reply, which is either the data or a reject.
     */
    private static BDict requestMetadata(PeerConnection peer, int piece) throws IOException {
        int ourId = 7;
        peer.send(new PeerMessage.Extended(0, Bencode.encode(new BDict(Map.of(
                "m", new BDict(Map.of("ut_metadata", new BInteger(ourId))))))));
        peer.send(new PeerMessage.Extended(UploadSession.OUR_METADATA_ID, Bencode.encode(new BDict(Map.of(
                "msg_type", new BInteger(0),
                "piece", new BInteger(piece))))));

        PeerMessage.Extended reply = nextExtended(peer, ourId, TIMEOUT);
        return (BDict) Bencode.decodePrefix(reply.payload()).value();
    }

    /** Reads messages until an extension message with the given ID arrives, skipping everything else. */
    private static PeerMessage.Extended nextExtended(PeerConnection peer, int id, Duration timeout) throws IOException {
        for (int received = 0; received < 20; received++) {
            PeerMessage message = peer.receive(timeout);
            if (message == null) {
                break;
            }
            if (message instanceof PeerMessage.Extended extended && extended.extendedId() == id) {
                return extended;
            }
        }
        throw new AssertionError("no extension message " + id + " arrived");
    }
}
