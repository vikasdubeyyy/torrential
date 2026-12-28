package com.vikasdubey.torrential.peer;

import java.util.function.LongSupplier;

/** Bytes per second over the last few seconds, for one direction of one peer. Thread-safe. */
public final class TransferMeter {

    private static final int SECONDS = 5;

    private final LongSupplier nanos;
    private final long[] bytes = new long[SECONDS + 1];
    private final long[] second = new long[SECONDS + 1];

    public TransferMeter() {
        this(System::nanoTime);
    }

    TransferMeter(LongSupplier nanos) {
        this.nanos = nanos;
    }

    public synchronized void add(long count) {
        long now = nanos.getAsLong() / 1_000_000_000L;
        int slot = Math.floorMod(now, bytes.length);
        if (second[slot] != now) {
            second[slot] = now;
            bytes[slot] = 0;
        }
        bytes[slot] += count;
    }

    /** The average over the last five whole seconds; the second still running is left out. */
    public synchronized long bytesPerSecond() {
        long now = nanos.getAsLong() / 1_000_000_000L;
        long total = 0;
        for (int i = 0; i < bytes.length; i++) {
            long age = now - second[i];
            if (age >= 1 && age <= SECONDS) {
                total += bytes[i];
            }
        }
        return total / SECONDS;
    }
}
