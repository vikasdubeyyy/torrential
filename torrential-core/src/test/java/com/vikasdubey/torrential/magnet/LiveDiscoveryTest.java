package com.vikasdubey.torrential.magnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.dht.DhtNode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.tracker.AnnounceEvent;
import com.vikasdubey.torrential.tracker.AnnounceRequest;
import com.vikasdubey.torrential.tracker.AnnounceResponse;
import com.vikasdubey.torrential.tracker.UdpTrackerClient;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Discovery on the public internet: a UDP tracker, the DHT, and a magnet link with no trackers.
 * Opt-in: run with {@code mvn test -Dtorrential.network=true}. Only announces and lookups are sent.
 * No pieces are downloaded.
 */
@EnabledIfSystemProperty(named = "torrential.network", matches = "true")
class LiveDiscoveryTest {

    private static final String DEBIAN_HEX = "7acf8fb590b2060dd9c3146ef770169d593433b0";
    private static final String UDP_TRACKER = "udp://tracker.opentrackr.org:1337/announce";
    private static final PeerId OUR_ID = PeerId.generate();

    @Test
    void announcesToAPublicUdpTracker() throws Exception {
        Sha1Hash infoHash = new Sha1Hash(HexFormat.of().parseHex(DEBIAN_HEX));
        AnnounceResponse response = new UdpTrackerClient(URI.create(UDP_TRACKER)).announce(new AnnounceRequest(
                infoHash, OUR_ID, 6881, 0, 0, 792723456L, AnnounceEvent.NONE, 50));

        assertTrue(response.intervalSeconds() > 0, "interval: " + response.intervalSeconds());
    }

    @Test
    void findsDebianPeersThroughTheDht() throws Exception {
        try (DhtNode dht = new DhtNode(0)) {
            dht.start();
            dht.bootstrap(DhtNode.defaultBootstrapNodes());
            assertTrue(dht.routingTableSize() > 0, "the bootstrap nodes answered");

            Sha1Hash debian = new Sha1Hash(HexFormat.of().parseHex(DEBIAN_HEX));
            assertFalse(dht.findPeers(debian).isEmpty(), "the DHT returned no peers for the Debian torrent");

            // A maintenance pass pings the table and refreshes it. Lookups must still work afterwards.
            int before = dht.routingTableSize();
            dht.maintain();
            assertTrue(dht.routingTableSize() > 0, "maintenance left the table empty (was " + before + ")");
            assertFalse(dht.findPeers(debian).isEmpty(), "lookups failed after maintenance");
        }
    }

    @Test
    void resolvesAMagnetLinkWithNoTrackersThroughTheDht() throws Exception {
        try (DhtNode dht = new DhtNode(0)) {
            dht.start();
            dht.bootstrap(DhtNode.defaultBootstrapNodes());

            MagnetLink link = MagnetLink.parse("magnet:?xt=urn:btih:" + DEBIAN_HEX + "&dn=debian");
            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, java.time.Duration.ofSeconds(60), dht);

            assertEquals("debian-13.7.0-amd64-netinst.iso", torrent.info().name());
            assertEquals(3024, torrent.info().pieceCount());
        }
    }
}
