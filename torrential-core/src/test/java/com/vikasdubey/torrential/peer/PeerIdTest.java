package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PeerIdTest {

    @Test
    void generatedIdHasClientPrefixAndDigits() {
        byte[] id = PeerId.generate().bytes();

        assertEquals(PeerId.LENGTH, id.length);
        assertArrayEquals("-TR0001-".getBytes(StandardCharsets.US_ASCII), Arrays.copyOf(id, 8));
        for (int i = 8; i < id.length; i++) {
            assertTrue(id[i] >= '0' && id[i] <= '9', "byte " + i + " is not a digit");
        }
    }

    @Test
    void generatedIdsDiffer() {
        assertNotEquals(PeerId.generate(), PeerId.generate());
    }

    @Test
    void rejectsWrongLength() {
        assertThrows(IllegalArgumentException.class, () -> new PeerId(new byte[19]));
    }

    @Test
    void copiesItsInput() {
        byte[] source = new byte[PeerId.LENGTH];
        PeerId id = new PeerId(source);
        source[0] = 1;
        assertEquals(0, id.bytes()[0]);
    }
}
