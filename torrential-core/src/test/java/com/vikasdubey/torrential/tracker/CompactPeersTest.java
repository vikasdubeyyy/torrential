package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompactPeersTest {

    @Test
    void parsesIpv4EntriesWithBigEndianPorts() throws Exception {
        byte[] data = {
            (byte) 192, (byte) 168, 1, 1, 0x1A, (byte) 0xE1,   // 192.168.1.1:6881
            10, 0, 0, 2, (byte) 0xC8, (byte) 0xD5,              // 10.0.0.2:51413
        };

        assertEquals(List.of(
                new InetSocketAddress(InetAddress.getByAddress(new byte[] {(byte) 192, (byte) 168, 1, 1}), 6881),
                new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, 2}), 51413)),
                CompactPeers.parse(data, CompactPeers.IPV4_ADDRESS_LENGTH));
    }

    @Test
    void emptyListYieldsNoPeers() {
        assertEquals(List.of(), CompactPeers.parse(new byte[0], CompactPeers.IPV4_ADDRESS_LENGTH));
    }

    @Test
    void skipsEntriesWithPortZero() {
        byte[] data = {1, 2, 3, 4, 0, 0, 5, 6, 7, 8, 0x00, 0x50};
        assertEquals(1, CompactPeers.parse(data, CompactPeers.IPV4_ADDRESS_LENGTH).size());
    }

    @Test
    void parsesIpv6EntriesWith18ByteLength() throws Exception {
        byte[] loopback = new byte[16];
        loopback[15] = 1;
        byte[] data = new byte[18];
        System.arraycopy(loopback, 0, data, 0, 16);
        data[16] = 0x1A;
        data[17] = (byte) 0xE1;

        assertEquals(List.of(new InetSocketAddress(InetAddress.getByAddress(loopback), 6881)),
                CompactPeers.parse(data, CompactPeers.IPV6_ADDRESS_LENGTH));
    }

    @Test
    void rejectsLengthThatIsNotWholeEntries() {
        byte[] data = new byte[7];
        assertThrows(TrackerException.class, () -> CompactPeers.parse(data, CompactPeers.IPV4_ADDRESS_LENGTH));
    }
}
