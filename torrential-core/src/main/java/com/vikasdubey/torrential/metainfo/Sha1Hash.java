package com.vikasdubey.torrential.metainfo;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/** A 20-byte SHA-1 digest. Used for the info-hash and for each piece hash. */
public record Sha1Hash(byte[] bytes) {

    public static final int LENGTH = 20;

    public Sha1Hash {
        if (bytes.length != LENGTH) {
            throw new MetainfoException("SHA-1 digest must be 20 bytes, got " + bytes.length);
        }
        bytes = bytes.clone();
    }

    public static Sha1Hash of(byte[] data) {
        try {
            return new Sha1Hash(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform provides SHA-1", e);
        }
    }

    /** Returns a copy, so callers cannot change this value. */
    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    /** Lowercase hex, the form used in magnet links and logs. */
    public String hex() {
        return HexFormat.of().formatHex(bytes);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Sha1Hash other && Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return hex();
    }
}
