package com.vikasdubey.torrential.magnet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.SpannedValue;
import com.vikasdubey.torrential.bencode.ByteSpan;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class MetadataFetcherTest {

    private static final PeerId OUR_ID = new PeerId("-TR0001-313131313131".getBytes(StandardCharsets.US_ASCII));
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** The info dictionary of the Debian torrent: about 60 KB, so four metadata pieces. */
    private static final byte[] INFO;
    private static final Sha1Hash INFO_HASH;

    static {
        try (InputStream in = MetadataFetcherTest.class.getResourceAsStream(
                "/torrents/debian-13.7.0-amd64-netinst.iso.torrent")) {
            byte[] torrent = in.readAllBytes();
            SpannedValue spanned = Bencode.decodeWithSpans(torrent);
            ByteSpan info = spanned.topLevelSpans().get("info");
            INFO = info.slice(torrent);
            INFO_HASH = Sha1Hash.of(INFO);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private PeerConnection connect(FakeMetadataPeer peer) throws IOException {
        return PeerConnection.open(peer.address(), INFO_HASH, OUR_ID, TIMEOUT, true);
    }

    @Test
    void fetchesTheWholeInfoDictionaryAcrossSeveralPieces() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD);
                PeerConnection connection = connect(peer)) {
            assertArrayEquals(INFO, MetadataFetcher.fetch(connection, INFO_HASH, TIMEOUT));
        }
    }

    @Test
    void aPeerThatRejectsARequestCausesAFailure() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.REJECT);
                PeerConnection connection = connect(peer)) {
            IOException e = assertThrows(IOException.class, () -> MetadataFetcher.fetch(connection, INFO_HASH, TIMEOUT));
            assertTrue(e.getMessage().contains("rejected"), e.getMessage());
        }
    }

    @Test
    void corruptMetadataFailsTheInfoHashCheck() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.CORRUPT);
                PeerConnection connection = connect(peer)) {
            IOException e = assertThrows(IOException.class, () -> MetadataFetcher.fetch(connection, INFO_HASH, TIMEOUT));
            assertTrue(e.getMessage().contains("info-hash"), e.getMessage());
        }
    }

    @Test
    void aPeerWithoutExtensionSupportIsRefused() throws Exception {
        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.NO_EXTENSION);
                PeerConnection connection = connect(peer)) {
            IOException e = assertThrows(IOException.class, () -> MetadataFetcher.fetch(connection, INFO_HASH, TIMEOUT));
            assertTrue(e.getMessage().contains("extension"), e.getMessage());
        }
    }

    @Test
    void pieceSizesAreFullExceptForTheLast() {
        // 60578 bytes: three full 16 KiB pieces, then a short one.
        assertArrayEquals(new int[] {16384, 16384, 16384, 60578 - 3 * 16384},
                new int[] {
                    MetadataFetcher.expectedPieceSize(60578, 0),
                    MetadataFetcher.expectedPieceSize(60578, 1),
                    MetadataFetcher.expectedPieceSize(60578, 2),
                    MetadataFetcher.expectedPieceSize(60578, 3),
                });
    }
}
