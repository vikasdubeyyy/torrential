package com.vikasdubey.torrential.peer;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.concurrent.atomic.LongAdder;

/**
 * A token bucket that limits how many bytes per second pass through it. The bucket holds one
 * second of tokens, so a burst of up to that much goes through unslowed. A block larger than the
 * tokens on hand is still allowed, and the caller sleeps until the resulting debt is paid off.
 *
 * <p>Thread-safe. Several connections can share one limiter, and then the rate applies to their total.
 * The rate can be changed while the limiter is in use. A limiter can have a parent, and then every
 * byte must fit both limits: a torrent's limiter with the whole engine's limiter as its parent
 * enforces the per-torrent and the global cap together. Every byte that passes is also counted, so
 * {@link #totalBytes} gives a speed when sampled over time.
 */
public final class RateLimiter {

    /** A limiter that never makes anyone wait, and whose rate cannot be changed. */
    public static final RateLimiter UNLIMITED = new RateLimiter(0, null, true);

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final RateLimiter parent;
    private final boolean fixed;
    private final LongAdder total = new LongAdder();
    private long bytesPerSecond;
    private double tokens;
    private long lastRefill;

    /**
     * @param bytesPerSecond the rate, or 0 for no limit
     */
    public RateLimiter(long bytesPerSecond) {
        this(bytesPerSecond, null, false);
    }

    /**
     * @param bytesPerSecond the rate, or 0 for no limit
     * @param parent a limiter that also applies to every byte passing through this one, or null
     */
    public RateLimiter(long bytesPerSecond, RateLimiter parent) {
        this(bytesPerSecond, parent, false);
    }

    private RateLimiter(long bytesPerSecond, RateLimiter parent, boolean fixed) {
        if (bytesPerSecond < 0) {
            throw new IllegalArgumentException("rate must not be negative: " + bytesPerSecond);
        }
        this.parent = parent;
        this.fixed = fixed;
        this.bytesPerSecond = bytesPerSecond;
        this.tokens = bytesPerSecond;
        this.lastRefill = System.nanoTime();
    }

    /**
     * Changes the rate for bytes that pass from now on. Threads already sleeping finish their wait.
     *
     * @param bytesPerSecond the new rate, or 0 for no limit
     */
    public synchronized void setRate(long bytesPerSecond) {
        if (fixed) {
            throw new UnsupportedOperationException("this limiter's rate is fixed");
        }
        if (bytesPerSecond < 0) {
            throw new IllegalArgumentException("rate must not be negative: " + bytesPerSecond);
        }
        this.bytesPerSecond = bytesPerSecond;
        this.tokens = Math.min(tokens, bytesPerSecond);
        this.lastRefill = System.nanoTime();
    }

    /** The current rate in bytes per second, 0 for no limit. */
    public synchronized long rate() {
        return bytesPerSecond;
    }

    /** Every byte that has passed this limiter so far, whether or not it was slowed. */
    public long totalBytes() {
        return total.sum();
    }

    /**
     * Takes {@code bytes} from the budget, sleeping until the budget has caught up with them.
     *
     * @throws InterruptedIOException if the thread is interrupted while it waits
     */
    public void acquire(int bytes) throws InterruptedIOException {
        long waitNanos = reserve(bytes);
        if (waitNanos > 0) {
            try {
                Thread.sleep(Duration.ofNanos(waitNanos));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted while waiting for the bandwidth limit");
            }
        }
    }

    /** Charges the bytes to this limiter and its parents, and returns how long the caller must wait. */
    private long reserve(int bytes) {
        total.add(bytes);
        long ownWait = 0;
        synchronized (this) {
            if (bytesPerSecond != 0) {
                long now = System.nanoTime();
                tokens = Math.min(bytesPerSecond, tokens + (now - lastRefill) * (double) bytesPerSecond / NANOS_PER_SECOND);
                lastRefill = now;
                tokens -= bytes;
                ownWait = tokens >= 0 ? 0 : (long) Math.ceil(-tokens * NANOS_PER_SECOND / bytesPerSecond);
            }
        }
        return parent == null ? ownWait : Math.max(ownWait, parent.reserve(bytes));
    }
}
