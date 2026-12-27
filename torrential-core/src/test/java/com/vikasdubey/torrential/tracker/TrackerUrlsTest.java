package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrackerUrlsTest {

    private static final Sha1Hash INFO_HASH = Sha1Hash.of("torrential test".getBytes(StandardCharsets.US_ASCII));
    private static final PeerId PEER_ID = new PeerId("-TR0001-123456789012".getBytes(StandardCharsets.US_ASCII));

    private static AnnounceRequest request() {
        return new AnnounceRequest(INFO_HASH, PEER_ID, 6881, 0, 0, 1000, AnnounceEvent.STARTED, 50);
    }

    @Test
    void aSilentTrackerListedFirstDoesNotDelayAnotherTracker() throws IOException {
        try (DatagramSocket silent = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                FakeUdpTracker answering = new FakeUdpTracker()) {
            // The silent socket never replies. Asked alone, it would hold us for its first 5 s wait.
            URI deadTracker = URI.create("udp://127.0.0.1:" + silent.getLocalPort());
            URI goodTracker = URI.create(answering.announceUrl());

            long start = System.nanoTime();
            AnnounceResponse response = TrackerUrls.announce(List.of(deadTracker, goodTracker), request());
            long millis = (System.nanoTime() - start) / 1_000_000;

            assertNotNull(response);
            assertTrue(millis < 4000, "announce took " + millis + " ms");
        }
    }

    @Test
    void anEmptyListIsRejected() {
        assertThrows(IOException.class, () -> TrackerUrls.announce(List.of(), request()));
    }
}
