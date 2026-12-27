package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PeerLedgerTest {

    private static PeerId id(String text) {
        return new PeerId(text.getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void countsBytesPerPeerAndDirection() {
        PeerLedger ledger = new PeerLedger();
        PeerId peer = id("-TR0001-000000000001");
        PeerId other = id("-TR0001-000000000002");

        ledger.receivedFrom(peer, 100);
        ledger.receivedFrom(peer, 50);
        ledger.sentTo(peer, 7);

        assertEquals(150, ledger.receivedFrom(peer));
        assertEquals(7, ledger.sentTo(peer));
        assertEquals(0, ledger.receivedFrom(other));
    }

    @Test
    void peersBehindOneAddressAreCountedSeparately() {
        // Two peers on the same NAT address have different IDs, so their figures do not mix.
        PeerLedger ledger = new PeerLedger();
        PeerId first = id("-TR0001-000000000003");
        PeerId second = id("-TR0001-000000000004");

        ledger.receivedFrom(first, 900);

        assertEquals(900, ledger.receivedFrom(first));
        assertEquals(0, ledger.receivedFrom(second));
    }

    @Test
    void decayHalvesCountsSoOldActivityFades() {
        PeerLedger ledger = new PeerLedger();
        PeerId peer = id("-TR0001-000000000005");
        ledger.receivedFrom(peer, 100);

        ledger.decay();
        assertEquals(50, ledger.receivedFrom(peer));

        ledger.decay();
        assertEquals(25, ledger.receivedFrom(peer));
    }
}
