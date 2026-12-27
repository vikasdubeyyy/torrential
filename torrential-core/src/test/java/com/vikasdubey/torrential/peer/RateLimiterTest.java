package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InterruptedIOException;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    @Test
    void unlimitedNeverWaits() throws Exception {
        long start = System.nanoTime();
        RateLimiter.UNLIMITED.acquire(100_000_000);
        assertTrue(millisSince(start) < 100, "unlimited took " + millisSince(start) + " ms");
    }

    @Test
    void aBurstUpToOneSecondOfTokensGoesThroughAtOnce() throws Exception {
        RateLimiter limiter = new RateLimiter(10_000);
        long start = System.nanoTime();
        limiter.acquire(10_000);
        assertTrue(millisSince(start) < 100, "a full bucket made the caller wait " + millisSince(start) + " ms");
    }

    @Test
    void anOverdraftMakesTheCallerWaitForTheRate() throws Exception {
        RateLimiter limiter = new RateLimiter(10_000);
        limiter.acquire(10_000);

        long start = System.nanoTime();
        limiter.acquire(5_000);

        // 5,000 bytes at 10,000 bytes per second is half a second of waiting.
        assertTrue(millisSince(start) >= 400, "waited only " + millisSince(start) + " ms");
    }

    @Test
    void aNegativeRateIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(-1));
    }

    @Test
    void interruptionIsReportedAsAnIOException() throws Exception {
        RateLimiter limiter = new RateLimiter(1_000);
        limiter.acquire(1_000);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> limiter.acquire(1_000));
        } finally {
            Thread.interrupted();
        }
    }
}
