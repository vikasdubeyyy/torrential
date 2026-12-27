package com.vikasdubey.torrential.magnet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class MagnetLinkTest {

    private static final String DEBIAN_HEX = "7acf8fb590b2060dd9c3146ef770169d593433b0";
    /** The same info-hash in base32, computed with Python's base64.b32encode. */
    private static final String DEBIAN_BASE32 = "PLHY7NMQWIDA3WODCRXPO4AWTVMTIM5Q";

    @Test
    void parsesAHexInfoHash() {
        MagnetLink link = MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_HEX);

        assertEquals(new Sha1Hash(HexFormat.of().parseHex(DEBIAN_HEX)), link.infoHash());
        assertNull(link.displayName());
        assertEquals(List.of(), link.trackers());
    }

    @Test
    void parsesABase32InfoHashToTheSameBytes() {
        assertEquals(MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_HEX).infoHash(),
                MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_BASE32).infoHash());
    }

    @Test
    void readsNameTrackersAndDirectPeers() throws Exception {
        String link = "magnet:?xt=urn:btih:" + DEBIAN_HEX
                + "&dn=debian%20netinst"
                + "&tr=http%3A%2F%2Ftracker.example.test%2Fannounce"
                + "&tr=udp%3A%2F%2Ftracker.example.test%3A6969"
                + "&x.pe=192.0.2.7%3A6881";

        MagnetLink parsed = MagnetLink.parse(link);

        assertEquals("debian netinst", parsed.displayName());
        assertEquals(List.of("http://tracker.example.test/announce", "udp://tracker.example.test:6969"),
                parsed.trackers());
        assertEquals(List.of(new InetSocketAddress(InetAddress.getByName("192.0.2.7"), 6881)), parsed.peers());
    }

    @Test
    void schemeIsCaseInsensitive() {
        assertEquals(MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_HEX).infoHash(),
                MagnetLink.parse("MAGNET:?xt=urn:btih:" + DEBIAN_HEX).infoHash());
    }

    @Test
    void ignoresUnknownParameters() {
        assertEquals(MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_HEX).infoHash(),
                MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_HEX + "&ws=http%3A%2F%2Fexample.test%2F&foo").infoHash());
    }

    @Test
    void rejectsNonMagnetText() {
        assertThrows(IllegalArgumentException.class, () -> MagnetLink.parse("https://example.test/?xt=urn:btih:" + DEBIAN_HEX));
    }

    @Test
    void rejectsALinkWithoutAnInfoHash() {
        assertThrows(IllegalArgumentException.class, () -> MagnetLink.parse("magnet:?dn=no-hash-here"));
        assertThrows(IllegalArgumentException.class, () -> MagnetLink.parse("magnet:?xt=urn:btmh:1220abcdef"));
    }

    @Test
    void rejectsAnInfoHashOfTheWrongLength() {
        assertThrows(IllegalArgumentException.class, () -> MagnetLink.parse("magnet:?xt=urn:btih:abc"));
    }

    @Test
    void base32DecodesKnownVectors() {
        // RFC 4648 test vectors, without padding: "f" is MY, and "fo" is MZXQ.
        assertArrayEquals("f".getBytes(StandardCharsets.US_ASCII), MagnetLink.base32("MY"));
        assertArrayEquals("fo".getBytes(StandardCharsets.US_ASCII), MagnetLink.base32("MZXQ"));
    }

    @Test
    void readsTheExactSourceAndWebSeedAddresses() {
        MagnetLink link = MagnetLink.parse("magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"
                + "&ws=https%3A%2F%2Fwebtorrent.io%2Ftorrents%2F&xs=https%3A%2F%2Fwebtorrent.io%2Ftorrents%2Fbig-buck-bunny.torrent");

        assertEquals(java.util.List.of("https://webtorrent.io/torrents/"), link.webSeeds());
        assertEquals(java.util.List.of("https://webtorrent.io/torrents/big-buck-bunny.torrent"), link.exactSources());
    }

    @Test
    void onlyWebAddressesAreKeptAsExactSourcesAndWebSeeds() {
        MagnetLink link = MagnetLink.parse("magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"
                + "&xs=file%3A%2F%2F%2FC%3A%2Fsecret.torrent&xs=ftp%3A%2F%2Fexample.com%2Fa.torrent&ws=javascript%3Aalert(1)"
                + "&xs=HTTP%3A%2F%2Fexample.com%2Fok.torrent");

        assertEquals(java.util.List.of("HTTP://example.com/ok.torrent"), link.exactSources());
        assertEquals(java.util.List.of(), link.webSeeds());
    }
}

