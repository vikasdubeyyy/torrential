package com.vikasdubey.torrential.bencode;

import java.io.ByteArrayOutputStream;

/** Entry point for reading and writing bencode. */
public final class Bencode {

    private Bencode() {}

    /**
     * Decodes one complete bencoded value.
     *
     * @throws BencodeException if the input is malformed or has trailing bytes
     */
    public static BValue decode(byte[] data) {
        return new BencodeDecoder(data).decodeAll();
    }

    /**
     * Decodes one complete bencoded value and records where each top-level dictionary
     * entry sits in the input. Used to hash the original bytes of the {@code info} dictionary.
     *
     * @throws BencodeException if the input is malformed or has trailing bytes
     */
    public static SpannedValue decodeWithSpans(byte[] data) {
        BencodeDecoder decoder = new BencodeDecoder(data);
        BValue value = decoder.decodeAll();
        return new SpannedValue(value, decoder.topLevelSpans());
    }

    /**
     * A value read from the start of some data, and how many bytes it used.
     *
     * @param value the decoded value
     * @param length the number of leading bytes the value occupies
     */
    public record Prefix(BValue value, int length) {}

    /**
     * Decodes the value at the start of {@code data}, and reports where it ends. Bytes after the
     * value are not checked, so a caller can read raw data that follows it.
     *
     * @throws BencodeException if the leading value is malformed
     */
    public static Prefix decodePrefix(byte[] data) {
        BencodeDecoder decoder = new BencodeDecoder(data);
        BValue value = decoder.decodePrefix();
        return new Prefix(value, decoder.position());
    }

    /** Encodes a value in canonical form, with dictionary keys sorted. */
    public static byte[] encode(BValue value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BencodeEncoder.encode(value, out);
        return out.toByteArray();
    }
}
