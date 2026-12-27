package com.vikasdubey.torrential.bencode;

import java.util.Arrays;

/**
 * A half-open range {@code [start, end)} of the bytes a value was decoded from.
 * The info-hash is the SHA-1 of the exact bytes of the {@code info} value, so the
 * decoder reports these ranges instead of making callers re-encode the value.
 */
public record ByteSpan(int start, int end) {

    public ByteSpan {
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("invalid span [" + start + ", " + end + ")");
        }
    }

    /** Returns a copy of the bytes this span covers within {@code data}. */
    public byte[] slice(byte[] data) {
        return Arrays.copyOfRange(data, start, end);
    }
}
