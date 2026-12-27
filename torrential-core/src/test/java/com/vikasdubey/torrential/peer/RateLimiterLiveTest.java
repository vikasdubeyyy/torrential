package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The parts of the limiter a manager relies on: changing the rate while in use, parents, and counting. */
class RateLimiterLiveTest {

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    @Test
    void theRateCanBeRaisedWhileInUse() throws Exception {
        RateLimiter limiter = new RateLimiter(1_000);
        limiter.acquire(1_000);

        limiter.setRate(0);

        long start = System.nanoTime();
        limiter.acquire(1_000_000);
        assertTrue(millisSince(start) < 100, "an unlimited limiter made the caller wait");
        assertEquals(0, limiter.rate());
    }

    @Test
    void theRateCanBeLoweredWhileInUse() throws Exception {
        RateLimiter limiter = new RateLimiter(0);
        limiter.acquire(5_000);

        limiter.setRate(10_000);
        limiter.acquire(10_000);
        long start = System.nanoTime();
        limiter.acquire(5_000);

        assertTrue(millisSince(start) >= 400, "waited only " + millisSince(start) + " ms");
        assertEquals(10_000, limiter.rate());
    }

    @Test
    void everyBytePassingIsCountedEvenWithoutALimit() throws Exception {
        RateLimiter limiter = new RateLimiter(0);
        limiter.acquire(300);
        limiter.acquire(700);
        assertEquals(1_000, limiter.totalBytes());
    }

    @Test
    void aChildWaitsForItsParentsCapToo() throws Exception {
        RateLimiter parent = new RateLimiter(10_000);
        RateLimiter child = new RateLimiter(0, parent);
        child.acquire(10_000);

        long start = System.nanoTime();
        child.acquire(5_000);

        assertTrue(millisSince(start) >= 400, "the parent's cap did not apply: " + millisSince(start) + " ms");
        assertEquals(15_000, child.totalBytes());
        assertEquals(15_000, parent.totalBytes());
    }

    @Test
    void aChildsOwnCapAppliesWhenTheParentIsOpen() throws Exception {
        RateLimiter parent = new RateLimiter(0);
        RateLimiter child = new RateLimiter(10_000, parent);
        child.acquire(10_000);

        long start = System.nanoTime();
        child.acquire(5_000);

        assertTrue(millisSince(start) >= 400);
    }

    @Test
    void theSharedUnlimitedLimiterCannotBeChanged() {
        assertThrows(UnsupportedOperationException.class, () -> RateLimiter.UNLIMITED.setRate(5));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(5).setRate(-1));
    }
}
