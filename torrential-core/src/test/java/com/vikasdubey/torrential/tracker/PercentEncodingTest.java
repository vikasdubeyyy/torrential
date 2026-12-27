package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PercentEncodingTest {

    @Test
    void leavesUnreservedAsciiUnchanged() {
        assertEquals("AZaz09-._~", PercentEncoding.encode("AZaz09-._~".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void escapesSpaceAndReservedCharactersWithUppercaseHex() {
        assertEquals("%20%2F%3F%26%3D%2B",
                PercentEncoding.encode(" /?&=+".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void escapesEveryBinaryByteWithoutUtf8Interpretation() {
        byte[] raw = {0x00, (byte) 0x80, (byte) 0xC3, (byte) 0xFF};
        assertEquals("%00%80%C3%FF", PercentEncoding.encode(raw));
    }

    @Test
    void encodesStartOfDebianInfoHash() {
        // The first bytes of the Debian netinst info-hash, 7acf8fb5... 0x7a is 'z', which is unreserved.
        byte[] raw = {0x7a, (byte) 0xcf, (byte) 0x8f, (byte) 0xb5};
        assertEquals("z%CF%8F%B5", PercentEncoding.encode(raw));
    }
}
