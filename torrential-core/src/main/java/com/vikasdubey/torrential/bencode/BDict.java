package com.vikasdubey.torrential.bencode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A bencoded dictionary. Keys are byte strings, stored as ISO-8859-1 text so
 * that each char maps to exactly one byte. Keys must therefore be Latin-1; use
 * {@link BString} for anything else.
 */
public record BDict(Map<String, BValue> entries) implements BValue {

    public BDict {
        Map<String, BValue> copy = new LinkedHashMap<>();
        for (Map.Entry<String, BValue> entry : entries.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "key");
            requireLatin1(key);
            copy.put(key, Objects.requireNonNull(entry.getValue(), "value"));
        }
        entries = Collections.unmodifiableMap(copy);
    }

    private static void requireLatin1(String key) {
        for (int i = 0; i < key.length(); i++) {
            if (key.charAt(i) > 0xFF) {
                throw new IllegalArgumentException(
                        "dictionary key is not ISO-8859-1 (byte string keys only): " + key);
            }
        }
    }
}
