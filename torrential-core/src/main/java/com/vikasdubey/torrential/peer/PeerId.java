package com.vikasdubey.torrential.peer;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Our 20-byte identifier, sent to trackers and peers. The "-TR0001-" prefix follows the
 * Azureus-style convention, which lets other clients recognize us. The rest is random digits.
 */
public record PeerId(byte[] bytes) {

    public static final int LENGTH = 20;

    private static final String PREFIX = "-TR0001-";
    private static final SecureRandom RANDOM = new SecureRandom();

    public PeerId {
        if (bytes.length != LENGTH) {
            throw new IllegalArgumentException("peer ID must be 20 bytes, got " + bytes.length);
        }
        bytes = bytes.clone();
    }

    public static PeerId generate() {
        byte[] id = new byte[LENGTH];
        byte[] prefix = PREFIX.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(prefix, 0, id, 0, prefix.length);
        for (int i = prefix.length; i < LENGTH; i++) {
            id[i] = (byte) ('0' + RANDOM.nextInt(10));
        }
        return new PeerId(id);
    }

    /** Returns a copy, so callers cannot change this value. */
    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PeerId other && Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return new String(bytes, StandardCharsets.US_ASCII);
    }
}
