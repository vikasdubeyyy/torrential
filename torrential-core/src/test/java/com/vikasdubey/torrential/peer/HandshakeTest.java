package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.net.ProtocolException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class HandshakeTest {

    private static final Sha1Hash INFO_HASH = new Sha1Hash(bytes(0x01, 20));
    private static final PeerId PEER_ID = new PeerId(bytesWithPrefix("-TR0001-", 20));

    @Test
    void encodesTheBep3Layout() {
        byte[] encoded = Handshake.of(INFO_HASH, PEER_ID).encode();

        assertEquals(Handshake.LENGTH, encoded.length);
        assertEquals(19, encoded[0]);
        assertEquals("BitTorrent protocol",
                new String(encoded, 1, 19, StandardCharsets.US_ASCII));
        for (int i = 20; i < 28; i++) {
            assertEquals(0, encoded[i], "reserved byte " + i);
        }
        assertEquals(INFO_HASH, new Sha1Hash(Arrays.copyOfRange(encoded, 28, 48)));
        assertEquals(PEER_ID, new PeerId(Arrays.copyOfRange(encoded, 48, 68)));
    }

    @Test
    void roundTripsThroughDecode() throws ProtocolException {
        Handshake original = new Handshake(0x0123456789ABCDEFL, INFO_HASH, PEER_ID);
        assertEquals(original, Handshake.decode(original.encode()));
    }

    @Test
    void extensionBitIsByteFiveBitFour() {
        // Bit 0x10 of reserved byte 5 (counting from 0) is the BEP 10 flag.
        long extension = 0x10L << 16;
        assertTrue(new Handshake(extension, INFO_HASH, PEER_ID).supportsExtensionProtocol());
        assertFalse(new Handshake(0L, INFO_HASH, PEER_ID).supportsExtensionProtocol());
    }

    @Test
    void decodeReadsExtensionBitFromWire() throws ProtocolException {
        byte[] wire = Handshake.of(INFO_HASH, PEER_ID).encode();
        wire[25] = 0x10; // reserved byte 5
        assertTrue(Handshake.decode(wire).supportsExtensionProtocol());
    }

    @Test
    void rejectsWrongLength() {
        assertThrows(ProtocolException.class, () -> Handshake.decode(new byte[67]));
        assertThrows(ProtocolException.class, () -> Handshake.decode(new byte[69]));
    }

    @Test
    void rejectsWrongProtocolLength() {
        byte[] wire = Handshake.of(INFO_HASH, PEER_ID).encode();
        wire[0] = 18;
        assertThrows(ProtocolException.class, () -> Handshake.decode(wire));
    }

    @Test
    void rejectsWrongProtocolName() {
        byte[] wire = Handshake.of(INFO_HASH, PEER_ID).encode();
        wire[1] = 'X';
        assertThrows(ProtocolException.class, () -> Handshake.decode(wire));
    }

    private static byte[] bytes(int value, int length) {
        byte[] out = new byte[length];
        Arrays.fill(out, (byte) value);
        return out;
    }

    private static byte[] bytesWithPrefix(String prefix, int length) {
        byte[] out = new byte[length];
        byte[] text = prefix.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(text, 0, out, 0, text.length);
        for (int i = text.length; i < length; i++) {
            out[i] = '0';
        }
        return out;
    }
}
