package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UdpTrackerClientTest {

    private static final Sha1Hash INFO_HASH = Sha1Hash.of("udp tracker test".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId PEER_ID = new PeerId("-TR0001-909090909090".getBytes(StandardCharsets.US_ASCII));

    private FakeUdpTracker tracker;

    @BeforeEach
    void startTracker() throws IOException {
        tracker = new FakeUdpTracker();
    }

    @AfterEach
    void stopTracker() {
        tracker.close();
    }

    private static AnnounceRequest request(AnnounceEvent event) {
        return new AnnounceRequest(INFO_HASH, PEER_ID, 6881, 0, 0, 1000, event, 50);
    }

    @Test
    void announceReturnsPeersAndSwarmCounts() throws Exception {
        UdpTrackerClient client = new UdpTrackerClient(URI.create(tracker.announceUrl()));

        AnnounceResponse response = client.announce(request(AnnounceEvent.STARTED));

        assertEquals(1800, response.intervalSeconds());
        assertEquals(3, response.seeders());
        assertEquals(2, response.leechers());
        assertEquals(1, response.peers().size());
        assertEquals(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 6881),
                response.peers().get(0));
    }

    @Test
    void connectionIdIsReusedWithinItsLifetime() throws Exception {
        UdpTrackerClient client = new UdpTrackerClient(URI.create(tracker.announceUrl()));

        client.announce(request(AnnounceEvent.NONE));
        client.announce(request(AnnounceEvent.NONE));

        assertEquals(1, tracker.connects());
        assertEquals(2, tracker.announces());
    }

    @Test
    void trackerErrorBecomesTrackerExceptionWithItsMessage() {
        tracker.setMode(FakeUdpTracker.Mode.REFUSE);
        UdpTrackerClient client = new UdpTrackerClient(URI.create(tracker.announceUrl()));

        TrackerException e = assertThrows(TrackerException.class, () -> client.announce(request(AnnounceEvent.STARTED)));
        assertTrue(e.getMessage().contains("torrent not registered"), e.getMessage());
    }

    @Test
    void silentTrackerFailsAfterItsAttempts() {
        tracker.setMode(FakeUdpTracker.Mode.SILENT);
        UdpTrackerClient client = new UdpTrackerClient(URI.create(tracker.announceUrl()), Duration.ofMillis(100), 2);

        assertThrows(IOException.class, () -> client.announce(request(AnnounceEvent.STARTED)));
    }

    @Test
    void rejectsUrlsThatAreNotUdpWithAPort() {
        assertThrows(IllegalArgumentException.class, () -> new UdpTrackerClient(URI.create("http://t.example:80/a")));
        assertThrows(IllegalArgumentException.class, () -> new UdpTrackerClient(URI.create("udp://t.example/a")));
    }
}
