package com.vikasdubey.torrential.tracker;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Parses the compact peer format from BEP 23 ({@code peers}) and BEP 7 ({@code peers6}).
 * Each entry is an address in network byte order followed by a big-endian port:
 * 6 bytes for IPv4, 18 bytes for IPv6.
 */
public final class CompactPeers {

    public static final int IPV4_ADDRESS_LENGTH = 4;
    public static final int IPV6_ADDRESS_LENGTH = 16;

    private CompactPeers() {}

    /**
     * Parses a compact list. Entries with port 0 are skipped, since no peer can be
     * reached on that port.
     *
     * @throws TrackerException if the length is not a whole number of entries
     */
    public static List<InetSocketAddress> parse(byte[] data, int addressLength) {
        int entryLength = addressLength + 2;
        if (data.length % entryLength != 0) {
            throw new TrackerException("compact peer list of " + data.length
                    + " bytes is not a multiple of " + entryLength);
        }
        List<InetSocketAddress> peers = new ArrayList<>(data.length / entryLength);
        for (int offset = 0; offset < data.length; offset += entryLength) {
            int portAt = offset + addressLength;
            int port = ((data[portAt] & 0xFF) << 8) | (data[portAt + 1] & 0xFF);
            if (port == 0) {
                continue;
            }
            byte[] address = Arrays.copyOfRange(data, offset, portAt);
            peers.add(new InetSocketAddress(toAddress(address), port));
        }
        return peers;
    }

    private static InetAddress toAddress(byte[] address) {
        try {
            return InetAddress.getByAddress(address);
        } catch (UnknownHostException e) {
            // Only reachable if the length is wrong, and callers always pass 4 or 16.
            throw new IllegalArgumentException("invalid address length " + address.length, e);
        }
    }
}
