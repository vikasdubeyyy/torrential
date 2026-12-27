package com.vikasdubey.torrential.bencode;

import java.util.Map;

/**
 * A decoded value together with the byte spans of its top-level dictionary entries.
 *
 * @param value the decoded value
 * @param topLevelSpans spans keyed by entry name; empty when the top-level value is not a dictionary
 */
public record SpannedValue(BValue value, Map<String, ByteSpan> topLevelSpans) {

    public SpannedValue {
        topLevelSpans = Map.copyOf(topLevelSpans);
    }
}
