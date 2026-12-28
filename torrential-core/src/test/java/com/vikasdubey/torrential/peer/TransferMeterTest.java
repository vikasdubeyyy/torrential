package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TransferMeterTest {

    private static final long SECOND = 1_000_000_000L;

    private final AtomicLong now = new AtomicLong(100 * SECOND);
    private final TransferMeter meter = new TransferMeter(now::get);

    @Test
    void averagesTheLastFiveWholeSecondsAndThenForgets() {
        meter.add(1000);
        assertEquals(0, meter.bytesPerSecond(), "the running second is not counted");

        now.addAndGet(SECOND);
        meter.add(4000);
        assertEquals(200, meter.bytesPerSecond());

        now.addAndGet(SECOND);
        assertEquals(1000, meter.bytesPerSecond());

        now.addAndGet(10 * SECOND);
        assertEquals(0, meter.bytesPerSecond());
    }
}
