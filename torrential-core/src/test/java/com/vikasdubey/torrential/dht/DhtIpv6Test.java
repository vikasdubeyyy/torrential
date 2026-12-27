package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.tracker.CompactPeers;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** IPv6 in the DHT (BEP 32): the compact formats, and a network that talks over ::1. */
class DhtIpv6Test {

    private static InetAddress loopbackV6() throws IOException {
        return InetAddress.getByName("::1");
    }

    private static boolean ipv6LoopbackAvailable() {
        try (DatagramSocket probe = new DatagramSocket(0, loopbackV6())) {
            return probe.getLocalAddress() != null;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    @Test
    void ipv6NodesUseTheBep32EntryLength() throws Exception {
        NodeId id = NodeId.random();
        Node node = new Node(id, new InetSocketAddress(loopbackV6(), 6881));

        byte[] compact = Node.encodeCompact6(List.of(node));

        assertEquals(Node.COMPACT6_LENGTH, compact.length, "20 bytes of ID, 16 of address, 2 of port");
        assertEquals(List.of(node), Node.decodeCompact6(compact));
    }

    @Test
    void ipv4NodesAreNotMixedIntoTheIpv6List() throws Exception {
        Node v4 = new Node(NodeId.random(), new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, 1}), 6881));
        assertEquals(0, Node.encodeCompact6(List.of(v4)).length);
    }

    @Test
    void ipv6PeersUseEighteenByteEntries() throws Exception {
        byte[] entry = new byte[18];
        System.arraycopy(loopbackV6().getAddress(), 0, entry, 0, 16);
        entry[16] = 0x1A;
        entry[17] = (byte) 0xE1;

        List<InetSocketAddress> peers = CompactPeers.parse(entry, CompactPeers.IPV6_ADDRESS_LENGTH);

        assertEquals(List.of(new InetSocketAddress(loopbackV6(), 6881)), peers);
    }

    @Test
    void aPeerAnnouncedOverIpv6IsFoundOverIpv6() throws Exception {
        Assumptions.assumeTrue(ipv6LoopbackAvailable(), "no IPv6 loopback on this machine");
        Sha1Hash torrent = Sha1Hash.of("ipv6 dht".getBytes(StandardCharsets.US_ASCII));

        try (DhtNode seed = new DhtNode(0); DhtNode announcer = new DhtNode(0); DhtNode searcher = new DhtNode(0)) {
            seed.start();
            announcer.start();
            searcher.start();
            InetSocketAddress seedV6 = new InetSocketAddress(loopbackV6(), seed.port());
            announcer.bootstrap(List.of(seedV6));
            searcher.bootstrap(List.of(seedV6));

            assertTrue(announcer.announce(torrent, 6881) >= 1, "the announcement reached a node");
            List<InetSocketAddress> peers = searcher.findPeers(torrent);

            assertTrue(peers.contains(new InetSocketAddress(loopbackV6(), 6881)), peers.toString());
        }
    }
}
