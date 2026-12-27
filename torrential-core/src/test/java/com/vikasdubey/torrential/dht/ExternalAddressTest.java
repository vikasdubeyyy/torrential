package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BString;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A DHT node learns its external address from replies, and gives itself an ID that fits it (BEP 42). */
class ExternalAddressTest {

    private static final DhtNode.Settings QUICK = new DhtNode.Settings(
            java.time.Duration.ofMillis(500), java.time.Duration.ofHours(1), java.time.Duration.ofHours(1));

    private static InetAddress ip(String text) throws Exception {
        return InetAddress.getByName(text);
    }

    @Test
    void aGeneratedIdIsValidForItsAddress() throws Exception {
        for (String address : List.of("124.31.75.21", "21.75.31.124", "8.8.8.8", "203.0.113.9")) {
            for (int attempt = 0; attempt < 50; attempt++) {
                NodeId id = NodeIdSecurity.generateFor(ip(address));
                assertTrue(NodeIdSecurity.isValid(id, ip(address)), address + " " + id);
            }
        }
    }

    @Test
    void aGeneratedIdIsNotValidForADifferentGlobalAddressMostOfTheTime() throws Exception {
        int accepted = 0;
        for (int attempt = 0; attempt < 200; attempt++) {
            if (NodeIdSecurity.isValid(NodeIdSecurity.generateFor(ip("124.31.75.21")), ip("21.75.31.124"))) {
                accepted++;
            }
        }
        // A wrong address matches 21 bits by chance, about once in two million.
        assertEquals(0, accepted);
    }

    @Test
    void generatedIdsDifferEvenForTheSameAddress() throws Exception {
        assertNotEquals(NodeIdSecurity.generateFor(ip("8.8.8.8")), NodeIdSecurity.generateFor(ip("8.8.8.8")));
    }

    @Test
    void anAddressBep42DoesNotCoverNeedsNoDerivedId() throws Exception {
        assertFalse(NodeIdSecurity.applies(ip("127.0.0.1")));
        assertFalse(NodeIdSecurity.applies(ip("192.168.1.9")));
        assertFalse(NodeIdSecurity.applies(ip("2001:db8::1")));
        assertTrue(NodeIdSecurity.applies(ip("8.8.8.8")));
    }

    @Test
    void theIdIsReplacedOnceEnoughDifferentNodesAgreeOnTheExternalAddress() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK)) {
            NodeId before = node.id();
            InetAddress external = ip("124.31.75.21");

            node.observeAddress(external, ip("1.1.1.1"));
            node.observeAddress(external, ip("2.2.2.2"));
            assertEquals(Optional.empty(), node.externalAddress());
            assertEquals(before, node.id());

            node.observeAddress(external, ip("3.3.3.3"));
            assertEquals(Optional.of(external), node.externalAddress());
            assertTrue(NodeIdSecurity.isValid(node.id(), external));
        }
    }

    @Test
    void oneNodeRepeatingItselfIsOnlyOneVote() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK)) {
            for (int i = 0; i < 10; i++) {
                node.observeAddress(ip("124.31.75.21"), ip("1.1.1.1"));
            }
            assertEquals(Optional.empty(), node.externalAddress());
        }
    }

    @Test
    void disagreeingReportsDoNotAddUp() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK)) {
            node.observeAddress(ip("124.31.75.21"), ip("1.1.1.1"));
            node.observeAddress(ip("21.75.31.124"), ip("2.2.2.2"));
            node.observeAddress(ip("8.8.8.8"), ip("3.3.3.3"));
            assertEquals(Optional.empty(), node.externalAddress());
        }
    }

    @Test
    void localAddressesAreNeverTakenAsTheExternalAddress() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK)) {
            NodeId before = node.id();
            for (String voter : List.of("1.1.1.1", "2.2.2.2", "3.3.3.3")) {
                node.observeAddress(ip("127.0.0.1"), ip(voter));
                node.observeAddress(ip("192.168.0.4"), ip(voter));
            }
            assertEquals(Optional.empty(), node.externalAddress());
            assertEquals(before, node.id());
        }
    }

    @Test
    void anIdThatAlreadyFitsTheAddressIsKept() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK)) {
            node.observeAddress(ip("124.31.75.21"), ip("1.1.1.1"));
            node.observeAddress(ip("124.31.75.21"), ip("2.2.2.2"));
            node.observeAddress(ip("124.31.75.21"), ip("3.3.3.3"));
            NodeId derived = node.id();

            node.observeAddress(ip("124.31.75.21"), ip("4.4.4.4"));

            assertEquals(derived, node.id());
        }
    }

    @Test
    void theRoutingTableSurvivesAnIdChange() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK); DhtNode other = new DhtNode(0, QUICK)) {
            node.start();
            other.start();
            other.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), node.port())));
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
            while (node.routingTableSize() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(1, node.routingTableSize());

            for (String voter : List.of("1.1.1.1", "2.2.2.2", "3.3.3.3")) {
                node.observeAddress(ip("124.31.75.21"), ip(voter));
            }

            assertEquals(1, node.routingTableSize());
        }
    }

    @Test
    void aReplyTellsTheQuerierWhichAddressItCameFrom() throws Exception {
        try (DhtNode node = new DhtNode(0, QUICK); DatagramSocket client = new DatagramSocket(0)) {
            node.start();
            client.setSoTimeout(2000);
            BDict args = new BDict(Map.of("id", new BString(NodeId.random().bytes())));
            byte[] ping = Message.query(new byte[] {7, 7}, "ping", args).encode();
            client.send(new DatagramPacket(ping, ping.length, InetAddress.getLoopbackAddress(), node.port()));

            DatagramPacket reply = new DatagramPacket(new byte[1500], 1500);
            client.receive(reply);
            Message answer = Message.decode(Arrays.copyOf(reply.getData(), reply.getLength())).orElseThrow();

            byte[] expected = {127, 0, 0, 1, (byte) (client.getLocalPort() >> 8), (byte) client.getLocalPort()};
            assertArrayEquals(expected, answer.observedAddress());
        }
    }

    @Test
    void theObservedAddressSurvivesEncodingAndIsIgnoredWhenMalformed() {
        BDict body = new BDict(Map.of("id", new BString(new byte[20])));
        byte[] six = {1, 2, 3, 4, 0x1A, (byte) 0xE1};

        Message decoded = Message.decode(Message.response(new byte[] {1}, body).withObservedAddress(six).encode())
                .orElseThrow();
        Message malformed = Message.decode(
                Message.response(new byte[] {1}, body).withObservedAddress(new byte[] {1, 2, 3}).encode())
                .orElseThrow();

        assertArrayEquals(six, decoded.observedAddress());
        assertEquals(null, malformed.observedAddress());
    }
}
