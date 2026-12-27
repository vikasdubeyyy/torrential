package com.vikasdubey.torrential.bencode;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * A bencoded byte string. Bencode strings are binary, not text: piece hashes
 * and peer addresses are raw bytes, so the content is kept as {@code byte[]}.
 */
public record BString(byte[] bytes) implements BValue {

    public BString {
        bytes = bytes.clone();
    }

    /** Returns a copy, so callers cannot change this value. */
    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    /** Decodes the bytes as UTF-8. Only meaningful for text fields such as names and paths. */
    public String asString() {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof BString other && Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return "BString[" + asString() + "]";
    }
}
