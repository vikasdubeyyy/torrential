package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.net.URI;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Announces to a real public tracker. Opt-in: run with {@code mvn test -Dtorrential.network=true}.
 * Uses the Debian netinst torrent, which is legal and well seeded.
 */
@EnabledIfSystemProperty(named = "torrential.network", matches = "true")
class LiveTrackerTest {

    private static final String DEBIAN_INFO_HASH = "7acf8fb590b2060dd9c3146ef770169d593433b0";
    private static final long DEBIAN_ISO_LENGTH = 792723456L;

    @Test
    void announcesToDebianTracker() throws IOException {
        HttpTrackerClient client = new HttpTrackerClient(URI.create("http://bttracker.debian.org:6969/announce"));
        Sha1Hash infoHash = new Sha1Hash(HexFormat.of().parseHex(DEBIAN_INFO_HASH));

        AnnounceResponse response = client.announce(new AnnounceRequest(
                infoHash, PeerId.generate(), 6881, 0, 0, DEBIAN_ISO_LENGTH, AnnounceEvent.NONE, 50));

        assertTrue(response.intervalSeconds() > 0, "interval: " + response.intervalSeconds());
        assertFalse(response.peers().isEmpty(), "tracker returned no peers");
    }
}
