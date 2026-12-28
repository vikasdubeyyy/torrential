package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PeerInfoTest {

    private static PeerId id(String text) {
        return new PeerId(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test
    void readsTheClientTagAndShowsNothingElseFromThePeer() {
        assertEquals("TR 0001", PeerInfo.clientOf(id("-TR0001-123456789012")));
        assertEquals("Unknown", PeerInfo.clientOf(id("M4-4-0--123456789012")));
        assertEquals("Unknown", PeerInfo.clientOf(id("-\u001b[2J00-123456789012")));
        assertEquals("Unknown", PeerInfo.clientOf(id("-\u00e9R0001-123456789012")));
    }
}
