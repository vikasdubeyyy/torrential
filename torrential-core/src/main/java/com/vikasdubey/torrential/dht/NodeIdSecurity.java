package com.vikasdubey.torrential.dht;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.zip.CRC32C;

/**
 * BEP 42: ties a node's ID to its IP address, so a node cannot choose an ID that places it next to
 * a target it wants to intercept. The first 21 bits of the ID must match a CRC32C of the masked
 * address, and the last three bits of the ID's final byte are the random value that went into
 * that CRC.
 *
 * <p>Only global IPv4 addresses are checked. Loopback and private addresses are exempt, since the
 * rule protects the public network and local networks have no such adversary. IPv6 is not checked
 * yet.
 */
final class NodeIdSecurity {

    private NodeIdSecurity() {}

    /**
     * True if the ID is acceptable for the address. An address that cannot be used at all (null)
     * is not acceptable.
     */
    static boolean isValid(NodeId id, InetAddress address) {
        if (address == null) {
            return false;
        }
        if (!(address instanceof Inet4Address) || isExempt(address)) {
            return true;
        }
        byte[] bytes = id.bytes();
        int crc = checksum(address.getAddress(), bytes[19] & 0x07);
        return (bytes[0] & 0xFF) == (crc >>> 24 & 0xFF)
                && (bytes[1] & 0xFF) == (crc >>> 16 & 0xFF)
                && (bytes[2] & 0xF8) == (crc >>> 8 & 0xF8);
    }

    /** True if BEP 42 ties node IDs to this address, so a node on it needs a derived ID. */
    static boolean applies(InetAddress address) {
        return address instanceof Inet4Address && !isExempt(address);
    }

    /**
     * A random ID that is valid for the address. For an address BEP 42 does not cover, the ID is
     * simply random.
     */
    static NodeId generateFor(InetAddress address) {
        byte[] bytes = NodeId.random().bytes();
        if (applies(address)) {
            int crc = checksum(address.getAddress(), bytes[19] & 0x07);
            bytes[0] = (byte) (crc >>> 24);
            bytes[1] = (byte) (crc >>> 16);
            bytes[2] = (byte) ((crc >>> 8 & 0xF8) | (bytes[2] & 0x07));
        }
        return new NodeId(bytes);
    }

    private static boolean isExempt(InetAddress address) {
        return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress();
    }

    /** CRC32C of the address, with its bits masked as BEP 42 specifies and the random value mixed in. */
    private static int checksum(byte[] ip, int r) {
        int masked = ((ip[0] & 0x03) << 24) | ((ip[1] & 0x0F) << 16) | ((ip[2] & 0x3F) << 8) | (ip[3] & 0xFF);
        int mixed = masked | (r << 29);
        byte[] input = {(byte) (mixed >>> 24), (byte) (mixed >>> 16), (byte) (mixed >>> 8), (byte) mixed};
        CRC32C crc = new CRC32C();
        crc.update(input);
        return (int) crc.getValue();
    }
}
