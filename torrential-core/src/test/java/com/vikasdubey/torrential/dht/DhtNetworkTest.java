package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real DHT nodes on loopback, talking UDP to each other. */
class DhtNetworkTest {

    private static final Sha1Hash TORRENT = Sha1Hash.of("dht test torrent".getBytes(StandardCharsets.US_ASCII));

    private final List<DhtNode> nodes = new ArrayList<>();

    @BeforeEach
    void startNodes() throws IOException {
        for (int i = 0; i < 5; i++) {
            DhtNode node = new DhtNode(0);
            node.start();
            nodes.add(node);
        }
    }

    @AfterEach
    void stopNodes() {
        nodes.forEach(DhtNode::close);
    }

    private static InetSocketAddress loopback(DhtNode node) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), node.port());
    }

    @Test
    void bootstrappingLearnsNodesInBothDirections() throws IOException {
        nodes.get(1).bootstrap(List.of(loopback(nodes.get(0))));

        assertTrue(nodes.get(1).routingTableSize() >= 1, "the joining node learned the seed");
        assertTrue(nodes.get(0).routingTableSize() >= 1, "the seed learned the joining node");
    }

    @Test
    void aPeerAnnouncedByOneNodeIsFoundByAnother() throws IOException {
        for (int i = 1; i < nodes.size(); i++) {
            nodes.get(i).bootstrap(List.of(loopback(nodes.get(0))));
        }

        int accepted = nodes.get(4).announce(TORRENT, 6881);
        assertTrue(accepted >= 1, "at least one node accepted the announcement");

        List<InetSocketAddress> peers = nodes.get(1).findPeers(TORRENT);
        assertTrue(peers.contains(new InetSocketAddress(InetAddress.getLoopbackAddress(), 6881)), peers.toString());
    }

    @Test
    void anAnnouncementWithAForgedTokenIsRefused() throws Exception {
        DhtNode target = nodes.get(0);
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            probe.setSoTimeout(3000);
            InetSocketAddress to = loopback(target);
            Message reply = exchange(probe, to, Message.query(new byte[] {1, 2}, "announce_peer", new BDict(Map.of(
                    "id", new BString(NodeId.random().bytes()),
                    "info_hash", new BString(TORRENT.bytes()),
                    "port", new BInteger(6881),
                    "token", new BString(new byte[] {9, 9, 9, 9, 9, 9, 9, 9})))));

            assertEquals(Message.Kind.ERROR, reply.kind());
            assertEquals(203, reply.errorCode());
        }
    }

    @Test
    void anUnknownMethodGetsAnErrorReply() throws Exception {
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            probe.setSoTimeout(3000);
            Message reply = exchange(probe, loopback(nodes.get(0)), Message.query(new byte[] {7, 7}, "frobnicate",
                    new BDict(Map.of("id", new BString(NodeId.random().bytes())))));

            assertEquals(Message.Kind.ERROR, reply.kind());
            assertEquals(204, reply.errorCode());
        }
    }

    @Test
    void aPingIsAnsweredWithTheNodesOwnId() throws Exception {
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            probe.setSoTimeout(3000);
            Message reply = exchange(probe, loopback(nodes.get(0)), Message.query(new byte[] {3, 3}, "ping",
                    new BDict(Map.of("id", new BString(NodeId.random().bytes())))));

            assertEquals(Message.Kind.RESPONSE, reply.kind());
            assertEquals(nodes.get(0).id(), new NodeId(((BString) reply.body().entries().get("id")).bytes()));
        }
    }

    /** Sends one query and waits for the reply to arrive on the same socket. */
    private static Message exchange(DatagramSocket socket, InetSocketAddress to, Message query) throws IOException {
        byte[] bytes = query.encode();
        socket.send(new DatagramPacket(bytes, bytes.length, to));
        byte[] buffer = new byte[4096];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);
        return Message.decode(Arrays.copyOf(packet.getData(), packet.getLength())).orElseThrow();
    }

    @Test
    void noPeersAreFoundForATorrentNobodyAnnounced() throws IOException {
        for (int i = 1; i < nodes.size(); i++) {
            nodes.get(i).bootstrap(List.of(loopback(nodes.get(0))));
        }
        assertFalse(nodes.get(2).findPeers(Sha1Hash.of("nobody has this".getBytes(StandardCharsets.US_ASCII)))
                .contains(new InetSocketAddress(InetAddress.getLoopbackAddress(), 6881)));
    }
}
