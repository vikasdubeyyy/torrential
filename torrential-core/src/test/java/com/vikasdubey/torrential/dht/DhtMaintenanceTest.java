package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Table upkeep: dead nodes leave, announced peers expire, and healthy nodes stay. */
class DhtMaintenanceTest {

    /** Short timeouts, and a maintenance interval long enough that only explicit passes run. */
    private static final DhtNode.Settings FAST = new DhtNode.Settings(
            Duration.ofMillis(300), Duration.ofHours(1), Duration.ofHours(1));

    private static InetSocketAddress loopback(DhtNode node) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), node.port());
    }

    @Test
    void aNodeThatStopsAnsweringIsDroppedAfterRepeatedTimeouts() throws IOException {
        DhtNode departed = new DhtNode(0, FAST);
        departed.start();
        try (DhtNode survivor = new DhtNode(0, FAST)) {
            survivor.start();
            survivor.bootstrap(List.of(loopback(departed)));
            assertTrue(survivor.routingTableSize() >= 1, "the other node was learned");

            departed.close();
            survivor.maintain();
            survivor.maintain();

            assertEquals(0, survivor.routingTableSize(), "two timeouts in a row remove the node");
        }
    }

    @Test
    void announcedPeersExpireAfterTheirLifetime() throws Exception {
        DhtNode.Settings shortLived = new DhtNode.Settings(
                Duration.ofMillis(300), Duration.ofHours(1), Duration.ofMillis(150));
        try (DhtNode seed = new DhtNode(0, shortLived); DhtNode announcer = new DhtNode(0, shortLived);
                DhtNode searcher = new DhtNode(0, shortLived)) {
            seed.start();
            announcer.start();
            searcher.start();
            announcer.bootstrap(List.of(loopback(seed)));
            searcher.bootstrap(List.of(loopback(seed)));

            Sha1Hash torrent = Sha1Hash.of("expiry test".getBytes(StandardCharsets.US_ASCII));
            assertTrue(announcer.announce(torrent, 6881) >= 1);
            InetSocketAddress announced = new InetSocketAddress(InetAddress.getLoopbackAddress(), 6881);
            assertTrue(searcher.findPeers(torrent).contains(announced), "the announcement is visible at first");

            Thread.sleep(300);
            // The announcer's lookup also reached the searcher, which stored the announcement too.
            // Each node expires its own store, so each one needs a maintenance pass.
            seed.maintain();
            announcer.maintain();
            searcher.maintain();

            assertFalse(searcher.findPeers(torrent).contains(announced), "the stale announcement is gone");
        }
    }

    @Test
    void aHealthyNodeSurvivesAMaintenancePass() throws IOException {
        try (DhtNode seed = new DhtNode(0, FAST); DhtNode other = new DhtNode(0, FAST)) {
            seed.start();
            other.start();
            other.bootstrap(List.of(loopback(seed)));
            int before = other.routingTableSize();

            other.maintain();

            assertTrue(other.routingTableSize() >= before, "live nodes are not removed by maintenance");
            assertTrue(other.routingTableSize() >= 1);
        }
    }
}
