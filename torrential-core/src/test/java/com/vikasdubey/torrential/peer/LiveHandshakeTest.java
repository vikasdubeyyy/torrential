package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.tracker.AnnounceEvent;
import com.vikasdubey.torrential.tracker.AnnounceRequest;
import com.vikasdubey.torrential.tracker.AnnounceResponse;
import com.vikasdubey.torrential.tracker.HttpTrackerClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Handshakes with real peers from the Debian swarm, then reads the bitfield and sends
 * {@code interested}. Opt-in: run with {@code mvn test -Dtorrential.network=true}. No pieces are requested.
 */
@EnabledIfSystemProperty(named = "torrential.network", matches = "true")
class LiveHandshakeTest {

    private static final String DEBIAN_INFO_HASH = "7acf8fb590b2060dd9c3146ef770169d593433b0";
    private static final long DEBIAN_ISO_LENGTH = 792723456L;
    /** 3024 pieces, one bit each, rounded up to whole bytes. */
    private static final int DEBIAN_BITFIELD_BYTES = 378;
    private static final int MAX_ATTEMPTS = 15;

    @Test
    void readsBitfieldFromAPeerInTheDebianSwarm() throws Exception {
        Sha1Hash infoHash = new Sha1Hash(HexFormat.of().parseHex(DEBIAN_INFO_HASH));
        PeerId ourId = PeerId.generate();
        List<InetSocketAddress> peers = announce(infoHash, ourId);

        try (PeerConnection connection = firstHandshake(peers, infoHash, ourId)) {
            // A peer may send keep-alives and other messages first, so read until its bitfield.
            PeerMessage.Bitfield bitfield = assertTimeoutPreemptively(Duration.ofSeconds(30),
                    () -> readBitfield(connection));

            assertEquals(DEBIAN_BITFIELD_BYTES, bitfield.bits().length);
            connection.send(new PeerMessage.Interested());
        }
    }

    private static List<InetSocketAddress> announce(Sha1Hash infoHash, PeerId ourId) throws IOException {
        AnnounceResponse response = new HttpTrackerClient(URI.create("http://bttracker.debian.org:6969/announce"))
                .announce(new AnnounceRequest(infoHash, ourId, 6881, 0, 0, DEBIAN_ISO_LENGTH, AnnounceEvent.NONE, 50));
        assertTrue(!response.peers().isEmpty(), "tracker returned no peers");
        return response.peers();
    }

    /** Returns the first peer that completes a handshake. Peers that time out or refuse are skipped. */
    private static PeerConnection firstHandshake(List<InetSocketAddress> peers, Sha1Hash infoHash, PeerId ourId) {
        int attempts = 0;
        for (InetSocketAddress peer : peers) {
            if (attempts == MAX_ATTEMPTS) {
                break;
            }
            attempts++;
            try {
                PeerConnection connection = PeerConnection.open(peer, infoHash, ourId, Duration.ofSeconds(5));
                assertEquals(infoHash, connection.remoteHandshake().infoHash());
                return connection;
            } catch (IOException e) {
                // Timeouts and refused connections are normal in a swarm. Try the next peer.
            }
        }
        throw new AssertionError("no peer completed a handshake in " + attempts + " attempts");
    }

    private static PeerMessage.Bitfield readBitfield(PeerConnection connection) throws IOException {
        for (int received = 0; received < 20; received++) {
            PeerMessage message = connection.receive();
            if (message instanceof PeerMessage.Bitfield bitfield) {
                return bitfield;
            }
        }
        throw new AssertionError("no bitfield in the first 20 messages");
    }
}
