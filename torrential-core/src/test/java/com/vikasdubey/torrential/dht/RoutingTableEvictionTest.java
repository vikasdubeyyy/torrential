package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoutingTableEvictionTest {

    /** Our ID is all zeros, so the bucket that holds it is the one that splits. */
    private static final NodeId SELF = new NodeId(new byte[20]);

    private static Node node(int firstByte, int port) {
        byte[] bytes = new byte[20];
        bytes[0] = (byte) firstByte;
        return new Node(new NodeId(bytes), new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
    }

    /**
     * With buckets of one node, adding the node with ID 0xff splits nothing and fills the root.
     * Adding 0x80 splits the root, and the far bucket then holds 0xff and cannot split again.
     */
    @Test
    void aFullFarBucketOffersItsLeastRecentlySeenNode() {
        RoutingTable table = new RoutingTable(SELF, 1);
        Node first = node(0xFF, 1001);
        Node candidate = node(0x80, 1002);
        assertTrue(table.add(first));

        assertFalse(table.add(candidate));

        assertEquals(first, table.leastRecentlySeenFor(candidate));
    }

    @Test
    void aStaleNodeGivesWayToTheCandidate() {
        RoutingTable table = new RoutingTable(SELF, 1);
        Node stale = node(0xFF, 1001);
        Node candidate = node(0x80, 1002);
        table.add(stale);
        table.add(candidate);

        assertTrue(table.replaceIfStale(stale, candidate));

        List<Node> all = table.all();
        assertTrue(all.contains(candidate));
        assertFalse(all.contains(stale));
    }

    @Test
    void aNodeThatIsNoLongerTheLeastRecentlySeenIsKept() {
        RoutingTable table = new RoutingTable(SELF, 1);
        Node stale = node(0xFF, 1001);
        Node candidate = node(0x80, 1002);
        table.add(stale);
        table.add(candidate);
        Node impostor = node(0xFE, 1003);

        assertFalse(table.replaceIfStale(impostor, candidate));

        assertTrue(table.all().contains(stale));
    }

    @Test
    void noEvictionIsNeededWhenTheBucketCanStillSplit() {
        RoutingTable table = new RoutingTable(SELF, 1);
        table.add(node(0xFF, 1001));

        // The root bucket is full, but it covers our own ID, so the candidate would split it instead.
        assertNull(table.leastRecentlySeenFor(node(0x80, 1002)));
    }

    @Test
    void noEvictionIsNeededForOurOwnIdOrAKnownAddress() {
        RoutingTable table = new RoutingTable(SELF, 1);
        Node first = node(0xFF, 1001);
        table.add(first);
        Node candidate = node(0x80, 1002);
        table.add(candidate);

        assertNull(table.leastRecentlySeenFor(new Node(SELF, candidate.address())));
        assertNull(table.leastRecentlySeenFor(new Node(new NodeId(new byte[20]), first.address())));
    }
}
