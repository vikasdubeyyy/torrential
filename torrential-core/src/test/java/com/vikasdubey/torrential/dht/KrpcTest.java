package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BString;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class KrpcTest {

    private static NodeId id(int leadingByte) {
        byte[] bytes = new byte[NodeId.LENGTH];
        bytes[0] = (byte) leadingByte;
        return new NodeId(bytes);
    }

    @Test
    void queryEncodesToTheBep5Layout() {
        Message query = Message.query(new byte[] {'a', 'a'}, "ping", new BDict(Map.of("id", new BString(new byte[20]))));

        String wire = new String(query.encode(), StandardCharsets.ISO_8859_1);

        assertEquals("d1:ad2:id20:" + "\0".repeat(20) + "e1:q4:ping1:t2:aa1:y1:qe", wire);
    }

    @Test
    void queryRoundTripsThroughDecode() {
        Message query = Message.query(new byte[] {1, 2}, "find_node",
                new BDict(Map.of("id", new BString(new byte[20]), "target", new BString(new byte[20]))));

        Optional<Message> decoded = Message.decode(query.encode());

        assertEquals(Message.Kind.QUERY, decoded.orElseThrow().kind());
        assertEquals("find_node", decoded.get().method());
        assertArrayEquals(new byte[] {1, 2}, decoded.get().transactionId());
    }

    @Test
    void responsesAndErrorsRoundTrip() {
        Message response = Message.decode(Message.response(new byte[] {5}, new BDict(Map.of(
                "id", new BString(new byte[20])))).encode()).orElseThrow();
        assertEquals(Message.Kind.RESPONSE, response.kind());

        Message error = Message.decode(Message.error(new byte[] {6}, 203, "bad token").encode()).orElseThrow();
        assertEquals(Message.Kind.ERROR, error.kind());
        assertEquals(203, error.errorCode());
        assertEquals("bad token", error.errorText());
    }

    @Test
    void malformedDatagramsAreIgnoredNotFatal() {
        assertFalse(Message.decode("not bencode".getBytes(StandardCharsets.US_ASCII)).isPresent());
        assertFalse(Message.decode("d1:ai1ee".getBytes(StandardCharsets.US_ASCII)).isPresent(), "no transaction ID");
        assertFalse(Message.decode("d1:t1:x1:y1:xe".getBytes(StandardCharsets.US_ASCII)).isPresent(), "unknown type");
    }

    @Test
    void compactNodesRoundTrip() throws Exception {
        List<Node> nodes = List.of(
                new Node(id(1), new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, 1}), 6881)),
                new Node(id(2), new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, 2}), 51413)));

        byte[] compact = Node.encodeCompact(nodes);

        assertEquals(2 * Node.COMPACT_LENGTH, compact.length);
        assertEquals(nodes, Node.decodeCompact(compact));
    }

    @Test
    void compactNodesIgnoreTrailingBytesAndPortZero() {
        byte[] data = new byte[Node.COMPACT_LENGTH + 5];
        assertEquals(0, Node.decodeCompact(data).size(), "a zero port is dropped and the partial tail ignored");
    }

    @Test
    void nodesAreOrderedByXorDistance() {
        NodeId target = id(0);
        assertTrue(NodeId.compareDistance(id(1), id(2), target) < 0, "1 xor 0 is closer than 2 xor 0");
        assertEquals(0, NodeId.compareDistance(id(3), id(3), target));
        assertTrue(NodeId.compareDistance(id(2), id(1), target) > 0, "2 xor 0 is farther than 1 xor 0");
    }

    @Test
    void nodeIdRejectsTheWrongLength() {
        assertThrows(IllegalArgumentException.class, () -> new NodeId(new byte[19]));
    }
}
