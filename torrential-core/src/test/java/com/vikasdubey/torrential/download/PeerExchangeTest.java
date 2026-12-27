package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.Bencode;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PeerExchangeTest {

    private static InetSocketAddress v4(int last, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, (byte) last}), port);
    }

    private static InetSocketAddress v6(int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName("::1"), port);
    }

    @Test
    void aMessageRoundTripsBothFamilies() throws Exception {
        List<InetSocketAddress> peers = List.of(v4(1, 6881), v4(2, 51413), v6(6882));

        assertEquals(peers, PeerExchange.parse(PeerExchange.message(peers)));
    }

    @Test
    void aMessageIsCappedAtMaxEntries() throws Exception {
        List<InetSocketAddress> peers = new ArrayList<>();
        for (int i = 0; i < PeerExchange.MAX_ENTRIES + 20; i++) {
            peers.add(v4(1 + (i % 200), 6000 + i));
        }

        assertEquals(PeerExchange.MAX_ENTRIES, PeerExchange.parse(PeerExchange.message(peers)).size());
    }

    @Test
    void ourHandshakeNamesTheExchangeId() {
        assertEquals(PeerExchange.OUR_ID, PeerExchange.remoteId(PeerExchange.handshake()));
    }

    @Test
    void aHandshakeWithoutExchangeGivesNoId() {
        byte[] handshake = Bencode.encode(new BDict(Map.of("m", new BDict(Map.of()))));
        assertEquals(0, PeerExchange.remoteId(handshake));
    }

    @Test
    void aMalformedMessageYieldsNothing() {
        assertTrue(PeerExchange.parse("not bencode".getBytes(StandardCharsets.US_ASCII)).isEmpty());

        // Five bytes is not a whole number of IPv4 entries, so the list is dropped.
        byte[] badLength = Bencode.encode(new BDict(Map.of("added", new BString(new byte[5]))));
        assertTrue(PeerExchange.parse(badLength).isEmpty());
    }
}
