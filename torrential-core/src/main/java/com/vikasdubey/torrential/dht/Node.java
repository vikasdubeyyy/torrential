package com.vikasdubey.torrential.dht;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * A DHT node: its identifier and address, with the compact encoding BEP 5 uses for lists of nodes.
 *
 * @param id the node's identifier
 * @param address the IPv4 address and UDP port
 */
public record Node(NodeId id, InetSocketAddress address) {

    /** One compact node entry: a 20-byte ID, a 4-byte IPv4 address, and a 2-byte port. */
    static final int COMPACT_LENGTH = 26;

    /** Encodes nodes in the compact form. IPv6 nodes are left out, since BEP 5 defines only IPv4 here. */
    public static byte[] encodeCompact(List<Node> nodes) {
        List<Node> ipv4 = new ArrayList<>();
        for (Node node : nodes) {
            if (node.address().getAddress() != null && node.address().getAddress().getAddress().length == 4) {
                ipv4.add(node);
            }
        }
        byte[] out = new byte[ipv4.size() * COMPACT_LENGTH];
        for (int i = 0; i < ipv4.size(); i++) {
            Node node = ipv4.get(i);
            int at = i * COMPACT_LENGTH;
            byte[] id = node.id().bytes();
            System.arraycopy(id, 0, out, at, NodeId.LENGTH);
            System.arraycopy(node.address().getAddress().getAddress(), 0, out, at + NodeId.LENGTH, 4);
            int port = node.address().getPort();
            out[at + 24] = (byte) (port >> 8);
            out[at + 25] = (byte) port;
        }
        return out;
    }

    /** One IPv6 compact node entry: a 20-byte ID, a 16-byte address, and a 2-byte port (BEP 32). */
    static final int COMPACT6_LENGTH = 38;

    /** Encodes IPv6 nodes in the BEP 32 {@code nodes6} form. IPv4 nodes are left out. */
    public static byte[] encodeCompact6(List<Node> nodes) {
        List<Node> ipv6 = nodes.stream().filter(node -> node.address().getAddress() instanceof Inet6Address).toList();
        byte[] out = new byte[ipv6.size() * COMPACT6_LENGTH];
        for (int i = 0; i < ipv6.size(); i++) {
            Node node = ipv6.get(i);
            int at = i * COMPACT6_LENGTH;
            System.arraycopy(node.id().bytes(), 0, out, at, NodeId.LENGTH);
            System.arraycopy(node.address().getAddress().getAddress(), 0, out, at + NodeId.LENGTH, 16);
            int port = node.address().getPort();
            out[at + 36] = (byte) (port >> 8);
            out[at + 37] = (byte) port;
        }
        return out;
    }

    /** Decodes the BEP 32 {@code nodes6} form. Trailing partial entries and port 0 are dropped, as for IPv4. */
    public static List<Node> decodeCompact6(byte[] data) {
        List<Node> nodes = new ArrayList<>();
        for (int at = 0; at + COMPACT6_LENGTH <= data.length; at += COMPACT6_LENGTH) {
            int port = ((data[at + 36] & 0xFF) << 8) | (data[at + 37] & 0xFF);
            if (port == 0) {
                continue;
            }
            byte[] id = new byte[NodeId.LENGTH];
            System.arraycopy(data, at, id, 0, NodeId.LENGTH);
            byte[] address = new byte[16];
            System.arraycopy(data, at + NodeId.LENGTH, address, 0, 16);
            try {
                nodes.add(new Node(new NodeId(id),
                        new InetSocketAddress(InetAddress.getByAddress(address), port)));
            } catch (UnknownHostException impossible) {
                // Only reachable with a wrong length, and this code always passes 16 bytes.
            }
        }
        return nodes;
    }

    /**
     * Decodes compact nodes. A trailing partial entry is ignored, and entries with port 0 are dropped.
     */
    public static List<Node> decodeCompact(byte[] data) {
        List<Node> nodes = new ArrayList<>();
        for (int at = 0; at + COMPACT_LENGTH <= data.length; at += COMPACT_LENGTH) {
            int port = ((data[at + 24] & 0xFF) << 8) | (data[at + 25] & 0xFF);
            if (port == 0) {
                continue;
            }
            byte[] id = new byte[NodeId.LENGTH];
            System.arraycopy(data, at, id, 0, NodeId.LENGTH);
            byte[] address = new byte[4];
            System.arraycopy(data, at + NodeId.LENGTH, address, 0, 4);
            try {
                nodes.add(new Node(new NodeId(id),
                        new InetSocketAddress(InetAddress.getByAddress(address), port)));
            } catch (UnknownHostException impossible) {
                // Only reachable with a wrong length, and this code always passes 4 bytes.
            }
        }
        return nodes;
    }
}
