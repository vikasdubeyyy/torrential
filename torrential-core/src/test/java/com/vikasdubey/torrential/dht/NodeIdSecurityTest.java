package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class NodeIdSecurityTest {

    /** An ID that matches 124.31.75.21 (BEP 42 vector), with random value 1 in the last byte. */
    private static NodeId idFor124() {
        byte[] bytes = new byte[20];
        Arrays.fill(bytes, (byte) 0x11);
        bytes[0] = 0x5F;
        bytes[1] = (byte) 0xBF;
        bytes[2] = (byte) 0xBD;
        bytes[19] = 0x01;
        return new NodeId(bytes);
    }

    /** An ID that matches 21.75.31.124 (BEP 42 vector), with random value 86 in the last byte. */
    private static NodeId idFor21() {
        byte[] bytes = new byte[20];
        Arrays.fill(bytes, (byte) 0x22);
        bytes[0] = 0x5A;
        bytes[1] = 0x3C;
        bytes[2] = (byte) 0xE9;
        bytes[19] = 86;
        return new NodeId(bytes);
    }

    private static InetAddress ip(String text) throws Exception {
        return InetAddress.getByName(text);
    }

    @Test
    void anIdMatchingItsGlobalAddressIsAccepted() throws Exception {
        assertTrue(NodeIdSecurity.isValid(idFor124(), ip("124.31.75.21")));
        assertTrue(NodeIdSecurity.isValid(idFor21(), ip("21.75.31.124")));
    }

    @Test
    void anIdMatchingAnotherAddressIsRejected() throws Exception {
        assertFalse(NodeIdSecurity.isValid(idFor124(), ip("21.75.31.124")));
        assertFalse(NodeIdSecurity.isValid(idFor21(), ip("124.31.75.21")));
    }

    @Test
    void localAndPrivateAddressesAreExempt() throws Exception {
        NodeId arbitrary = new NodeId(new byte[20]);

        assertTrue(NodeIdSecurity.isValid(arbitrary, ip("127.0.0.1")));
        assertTrue(NodeIdSecurity.isValid(arbitrary, ip("192.168.1.5")));
    }

    @Test
    void anAddressThatCannotBeUsedIsRejected() {
        assertFalse(NodeIdSecurity.isValid(idFor124(), null));
    }
}
