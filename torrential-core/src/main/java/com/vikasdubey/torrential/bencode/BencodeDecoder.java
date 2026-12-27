package com.vikasdubey.torrential.bencode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses the BEP 3 grammar. Syntax is strict: leading zeros, negative zero,
 * duplicate keys, and trailing bytes are rejected. Dictionary keys may appear
 * out of order, because many real torrents have them that way.
 */
final class BencodeDecoder {

    /** Deep enough for any real torrent. Stops hostile input from exhausting the stack. */
    private static final int MAX_DEPTH = 512;

    private final byte[] data;
    private final Map<String, ByteSpan> topSpans = new LinkedHashMap<>();
    private int pos;
    private int depth;

    BencodeDecoder(byte[] data) {
        this.data = data;
    }

    BValue decodeAll() {
        BValue value = parseValue();
        if (pos != data.length) {
            throw error("trailing data after value");
        }
        return value;
    }

    /**
     * Decodes the value at the start of the input, and leaves any bytes after it unread.
     * Used where a value is followed by raw data, as in BEP 9 metadata messages.
     */
    BValue decodePrefix() {
        return parseValue();
    }

    /** Number of bytes consumed so far. */
    int position() {
        return pos;
    }

    /** Byte spans of the entries of a top-level dictionary. Empty for any other top-level value. */
    Map<String, ByteSpan> topLevelSpans() {
        return Collections.unmodifiableMap(topSpans);
    }

    private BValue parseValue() {
        if (pos >= data.length) {
            throw error("unexpected end of input");
        }
        int c = data[pos] & 0xFF;
        return switch (c) {
            case 'i' -> parseInteger();
            case 'l' -> parseList();
            case 'd' -> parseDict();
            case '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> parseString();
            default -> throw error("unexpected byte 0x" + Integer.toHexString(c));
        };
    }

    private BInteger parseInteger() {
        pos++; // 'i'
        int start = pos;
        if (pos < data.length && data[pos] == '-') {
            pos++;
        }
        int digitsStart = pos;
        while (pos < data.length && isDigit(data[pos])) {
            pos++;
        }
        int digitCount = pos - digitsStart;
        if (digitCount == 0) {
            throw error("integer has no digits");
        }
        if (pos >= data.length || data[pos] != 'e') {
            throw error("integer is not terminated by 'e'");
        }
        boolean negative = digitsStart > start;
        if (data[digitsStart] == '0' && (digitCount > 1 || negative)) {
            throw error("integer has a leading zero or is negative zero");
        }
        String text = new String(data, start, pos - start, StandardCharsets.US_ASCII);
        pos++; // 'e'
        try {
            return new BInteger(Long.parseLong(text));
        } catch (NumberFormatException e) {
            throw error("integer is outside the 64-bit range");
        }
    }

    private BString parseString() {
        int start = pos;
        while (pos < data.length && isDigit(data[pos])) {
            pos++;
        }
        int digitCount = pos - start;
        if (digitCount == 0 || pos >= data.length || data[pos] != ':') {
            throw error("string length is malformed");
        }
        if (digitCount > 1 && data[start] == '0') {
            throw error("string length has a leading zero");
        }
        if (digitCount > 18) {
            throw error("string length is too large");
        }
        long length = Long.parseLong(new String(data, start, digitCount, StandardCharsets.US_ASCII));
        pos++; // ':'
        if (length > data.length - pos) {
            throw error("string length exceeds remaining input");
        }
        byte[] bytes = Arrays.copyOfRange(data, pos, pos + (int) length);
        pos += (int) length;
        return new BString(bytes);
    }

    private BList parseList() {
        enter();
        pos++; // 'l'
        List<BValue> items = new ArrayList<>();
        while (!atTerminator()) {
            items.add(parseValue());
        }
        pos++; // 'e'
        depth--;
        return new BList(items);
    }

    private BDict parseDict() {
        enter();
        pos++; // 'd'
        Map<String, BValue> entries = new LinkedHashMap<>();
        while (!atTerminator()) {
            if (!isDigit(data[pos])) {
                throw error("dictionary key is not a string");
            }
            String key = new String(parseString().bytes(), StandardCharsets.ISO_8859_1);
            if (entries.containsKey(key)) {
                throw error("duplicate dictionary key");
            }
            int valueStart = pos;
            entries.put(key, parseValue());
            if (depth == 1) {
                topSpans.put(key, new ByteSpan(valueStart, pos));
            }
        }
        pos++; // 'e'
        depth--;
        return new BDict(entries);
    }

    /** True when the current byte closes a list or dictionary. Fails at end of input. */
    private boolean atTerminator() {
        if (pos >= data.length) {
            throw error("unterminated list or dictionary");
        }
        return data[pos] == 'e';
    }

    private void enter() {
        if (++depth > MAX_DEPTH) {
            throw error("nesting exceeds " + MAX_DEPTH + " levels");
        }
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private BencodeException error(String message) {
        return new BencodeException(message + " at offset " + pos);
    }
}
