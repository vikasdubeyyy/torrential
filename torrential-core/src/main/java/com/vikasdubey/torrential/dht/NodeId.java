package com.vikasdubey.torrential.dht;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * A 160-bit identifier, for DHT nodes and for torrents (BEP 5). Two identifiers are "close" when
 * their XOR, read as a big-endian number, is small. That is the distance the whole DHT is built on.
 */
public record NodeId(byte[] bytes) {

    public static final int LENGTH = 20;

    private static final SecureRandom RANDOM = new SecureRandom();

    public NodeId {
        if (bytes.length != LENGTH) {
            throw new IllegalArgumentException("node ID must be 20 bytes, got " + bytes.length);
        }
        bytes = bytes.clone();
    }

    public static NodeId random() {
        byte[] id = new byte[LENGTH];
        RANDOM.nextBytes(id);
        return new NodeId(id);
    }

    /** Returns a copy, so callers cannot change this value. */
    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    /** The bit at {@code index} (0 is the most significant), as 0 or 1. */
    static int bit(NodeId id, int index) {
        return (id.bytes[index >> 3] >> (7 - (index & 7))) & 1;
    }

    /** True when the first {@code bits} bits of {@code a} and {@code b} are equal. */
    static boolean sharePrefix(NodeId a, NodeId b, int bits) {
        for (int i = 0; i < bits; i++) {
            if (bit(a, i) != bit(b, i)) {
                return false;
            }
        }
        return true;
    }

    /** A copy of {@code id} with the bit at {@code index} flipped. */
    static NodeId flipBit(NodeId id, int index) {
        byte[] bytes = id.bytes.clone();
        bytes[index >> 3] ^= (byte) (0x80 >>> (index & 7));
        return new NodeId(bytes);
    }

    /** A random ID that shares the first {@code bits} bits of {@code prefix}. */
    static NodeId randomWithinPrefix(NodeId prefix, int bits) {
        NodeId random = random();
        byte[] bytes = random.bytes;
        for (int i = 0; i < bits; i++) {
            int wanted = bit(prefix, i);
            if (bit(random, i) != wanted) {
                bytes[i >> 3] ^= (byte) (0x80 >>> (i & 7));
            }
        }
        return new NodeId(bytes);
    }

    /**
     * Compares two identifiers by their distance from {@code target}. A negative result means
     * {@code a} is closer.
     */
    public static int compareDistance(NodeId a, NodeId b, NodeId target) {
        for (int i = 0; i < LENGTH; i++) {
            int da = (a.bytes[i] ^ target.bytes[i]) & 0xFF;
            int db = (b.bytes[i] ^ target.bytes[i]) & 0xFF;
            if (da != db) {
                return Integer.compare(da, db);
            }
        }
        return 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof NodeId other && Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return HexFormat.of().formatHex(bytes);
    }
}
