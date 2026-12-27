package com.vikasdubey.torrential.gui.service;

/** Global speed caps in bytes per second; 0 means unlimited. */
public record BandwidthLimits(long maxDownBytesPerSecond, long maxUpBytesPerSecond) {
    public static final BandwidthLimits UNLIMITED = new BandwidthLimits(0, 0);

    public BandwidthLimits {
        if (maxDownBytesPerSecond < 0 || maxUpBytesPerSecond < 0) {
            throw new IllegalArgumentException("limits must not be negative");
        }
    }
}
