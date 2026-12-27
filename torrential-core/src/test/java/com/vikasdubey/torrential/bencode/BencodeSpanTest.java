package com.vikasdubey.torrential.bencode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BencodeSpanTest {

    @Test
    void recordsSpansOfTopLevelEntries() {
        byte[] input = ascii("d3:cow3:moo4:spam4:eggse");
        SpannedValue spanned = Bencode.decodeWithSpans(input);

        assertEquals("3:moo", text(spanned.topLevelSpans().get("cow").slice(input)));
        assertEquals("4:eggs", text(spanned.topLevelSpans().get("spam").slice(input)));
    }

    @Test
    void spanOfNestedDictionaryCoversExactlyItsOwnBytes() {
        byte[] input = ascii("d4:infod1:xi1eee");
        SpannedValue spanned = Bencode.decodeWithSpans(input);

        assertEquals("d1:xi1ee", text(spanned.topLevelSpans().get("info").slice(input)));
    }

    @Test
    void recordsOnlyTopLevelKeys() {
        SpannedValue spanned = Bencode.decodeWithSpans(ascii("d4:infod1:xi1eee"));

        assertEquals(1, spanned.topLevelSpans().size());
        assertTrue(spanned.topLevelSpans().containsKey("info"));
    }

    @Test
    void noSpansWhenTopLevelIsNotADictionary() {
        assertTrue(Bencode.decodeWithSpans(ascii("li1ee")).topLevelSpans().isEmpty());
    }

    @Test
    void spanValueMatchesPlainDecode() {
        byte[] input = ascii("d4:spaml1:a1:bee");
        assertEquals(Bencode.decode(input), Bencode.decodeWithSpans(input).value());
    }

    @Test
    void decodePrefixReadsTheLeadingValueAndReportsItsLength() {
        byte[] data = ascii("d1:ai1ee" + "raw bytes after it");

        Bencode.Prefix prefix = Bencode.decodePrefix(data);

        assertEquals(Bencode.decode(ascii("d1:ai1ee")), prefix.value());
        assertEquals(8, prefix.length());
    }

    @Test
    void decodePrefixStillRejectsAMalformedLeadingValue() {
        assertThrows(BencodeException.class, () -> Bencode.decodePrefix(ascii("i3")));
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }
}
