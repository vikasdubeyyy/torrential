package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoutingTableTest {

    private static NodeId id(int leadingByte, int secondByte) {
        byte[] bytes = new byte[NodeId.LENGTH];
        bytes[0] = (byte) leadingByte;
        bytes[1] = (byte) secondByte;
        return new NodeId(bytes);
    }

    /** A node with the given ID, at a distinct loopback port so each one has its own address. */
    private static Node node(NodeId id, int port) throws Exception {
        return new Node(id, new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
    }

    @Test
    void aBucketFarFromUsCannotSplitSoItStopsAtItsSize() throws Exception {
        // Our ID starts with a zero bit. Nodes whose IDs start with a one bit lie in a bucket that
        // does not hold us, so it never splits. Only eight of them fit.
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        int accepted = 0;
        for (int i = 0; i < 20; i++) {
            if (table.add(node(id(0x80 + i, 0), 6000 + i))) {
                accepted++;
            }
        }

        assertEquals(8, accepted);
        assertEquals(8, table.size());
    }

    @Test
    void ourOwnBucketSplitsSoNearNodesKeepTheirPlace() throws Exception {
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        for (int i = 0; i < 8; i++) {
            table.add(node(id(0x80 + i, 0), 6000 + i));
        }
        int near = 0;
        for (int i = 0; i < 24; i++) {
            if (table.add(node(id(i, i * 7), 7000 + i))) {
                near++;
            }
        }

        assertTrue(near > 8, "the bucket holding us splits, so more than one bucket's worth of near nodes fit");
        assertEquals(8 + near, table.size());
    }

    @Test
    void theClosestNodesComeFirst() throws Exception {
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        table.add(node(id(0x10, 0), 6001));
        table.add(node(id(0x20, 0), 6002));
        table.add(node(id(0x30, 0), 6003));

        List<Node> closest = table.closest(id(0, 0), 2);

        assertEquals(id(0x10, 0), closest.get(0).id());
        assertEquals(id(0x20, 0), closest.get(1).id());
    }

    @Test
    void ourOwnIdIsNeverAdded() throws Exception {
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        assertFalse(table.add(node(id(0, 0), 6001)));
        assertEquals(0, table.size());
    }

    @Test
    void twoFailuresRemoveANode() throws Exception {
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        Node stale = node(id(0x40, 0), 6001);
        table.add(stale);

        table.recordFailure(stale.address());
        assertEquals(1, table.size(), "one timeout is forgiven");
        table.recordFailure(stale.address());
        assertEquals(0, table.size(), "a second timeout in a row removes it");
    }

    @Test
    void aNodeThatAnswersAgainClearsItsFailures() throws Exception {
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        Node node = node(id(0x40, 0), 6001);
        table.add(node);
        table.recordFailure(node.address());

        table.add(node);
        table.recordFailure(node.address());

        assertEquals(1, table.size(), "the answer reset the count, so one more timeout is still forgiven");
    }

    @Test
    void refreshTargetsCoverEveryBucket() throws Exception {
        RoutingTable table = new RoutingTable(id(0, 0), 8);
        assertEquals(1, table.refreshTargets().size(), "a new table is one bucket");

        for (int i = 0; i < 8; i++) {
            table.add(node(id(0x80 + i, 0), 6000 + i));
        }
        table.add(node(id(0x10, 0), 7000));

        assertTrue(table.refreshTargets().size() > 1, "splitting produced more buckets");
    }

    @Test
    void aRandomIdInsideAPrefixKeepsThePrefix() {
        NodeId prefix = id(0b1010_0000, 0);
        for (int i = 0; i < 50; i++) {
            NodeId inside = NodeId.randomWithinPrefix(prefix, 3);
            assertTrue(NodeId.sharePrefix(prefix, inside, 3));
        }
    }

    @Test
    void flippingABitLeavesTheOriginalAlone() {
        NodeId original = id(0, 0);
        NodeId flipped = NodeId.flipBit(original, 0);

        assertEquals(0, original.bytes()[0], "the original is unchanged");
        assertEquals(0x80, flipped.bytes()[0] & 0xFF);
    }
}
