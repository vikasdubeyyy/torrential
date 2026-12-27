package com.vikasdubey.torrential.engine;

/**
 * Upload and download caps for a session, in bytes per second. Zero means no limit.
 */
public record Bandwidth(long downloadBytesPerSecond, long uploadBytesPerSecond) {

    public static final Bandwidth UNLIMITED = new Bandwidth(0, 0);

    public Bandwidth {
        if (downloadBytesPerSecond < 0 || uploadBytesPerSecond < 0) {
            throw new IllegalArgumentException("bandwidth limits must not be negative");
        }
    }
}
