package com.vikasdubey.torrential.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class UdpRetryScheduleTest {

    @Test
    void eachRetryWaitsTwiceAsLongUntilTheCap() {
        Duration base = Duration.ofSeconds(2);

        assertEquals(Duration.ofSeconds(2), UdpTrackerClient.waitFor(base, 0));
        assertEquals(Duration.ofSeconds(4), UdpTrackerClient.waitFor(base, 1));
        assertEquals(Duration.ofSeconds(8), UdpTrackerClient.waitFor(base, 2));
    }

    @Test
    void waitNeverExceedsTheCap() {
        Duration base = Duration.ofSeconds(2);

        assertEquals(UdpTrackerClient.MAX_ATTEMPT_WAIT, UdpTrackerClient.waitFor(base, 3));
        assertEquals(UdpTrackerClient.MAX_ATTEMPT_WAIT, UdpTrackerClient.waitFor(base, 40));
    }
}
