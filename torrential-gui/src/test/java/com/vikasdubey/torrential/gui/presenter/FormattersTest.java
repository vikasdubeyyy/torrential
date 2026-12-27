package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FormattersTest {
    @Test
    void bytesUseBinaryUnits() {
        assertEquals("0 B", Formatters.bytes(0));
        assertEquals("1023 B", Formatters.bytes(1023));
        assertEquals("1.0 KiB", Formatters.bytes(1024));
        assertEquals("1.5 MiB", Formatters.bytes(1536 * 1024));
        assertEquals("3.0 GiB", Formatters.bytes(3L * 1024 * 1024 * 1024));
    }

    @Test
    void idleRateIsDash() {
        assertEquals("-", Formatters.rate(0));
        assertEquals("2.0 KiB/s", Formatters.rate(2048));
    }

    @Test
    void percentHasOneDecimal() {
        assertEquals("42.5%", Formatters.percent(0.425));
        assertEquals("100.0%", Formatters.percent(1));
    }

    @Test
    void etaPicksTwoLargestUnits() {
        assertEquals("\u221e", Formatters.eta(-1));
        assertEquals("45s", Formatters.eta(45));
        assertEquals("2m 05s", Formatters.eta(125));
        assertEquals("1h 02m", Formatters.eta(3720));
        assertEquals("2d 3h", Formatters.eta(2 * 86_400 + 3 * 3_600 + 59));
    }
}
