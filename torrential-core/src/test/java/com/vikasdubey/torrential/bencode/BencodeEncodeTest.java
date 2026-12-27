package com.vikasdubey.torrential.bencode;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BencodeEncodeTest {

    @Test
    void encodesIntegers() {
        assertArrayEquals(ascii("i0e"), Bencode.encode(new BInteger(0)));
        assertArrayEquals(ascii("i-42e"), Bencode.encode(new BInteger(-42)));
        assertArrayEquals(ascii("i-9223372036854775808e"), Bencode.encode(new BInteger(Long.MIN_VALUE)));
    }

    @Test
    void encodesStringWithLengthPrefix() {
        assertArrayEquals(ascii("4:spam"), Bencode.encode(new BString(ascii("spam"))));
        assertArrayEquals(ascii("0:"), Bencode.encode(new BString(new byte[0])));
    }

    @Test
    void encodesListFromBep3Example() {
        BList list = new BList(List.of(new BString(ascii("spam")), new BString(ascii("eggs"))));
        assertArrayEquals(ascii("l4:spam4:eggse"), Bencode.encode(list));
    }

    @Test
    void encodesEmptyList() {
        assertArrayEquals(ascii("le"), Bencode.encode(new BList(List.of())));
    }

    @Test
    void sortsDictKeysRegardlessOfInsertionOrder() {
        Map<String, BValue> entries = new LinkedHashMap<>();
        entries.put("spam", new BString(ascii("eggs")));
        entries.put("cow", new BString(ascii("moo")));
        assertArrayEquals(ascii("d3:cow3:moo4:spam4:eggse"), Bencode.encode(new BDict(entries)));
    }

    @Test
    void sortsDictKeysByUnsignedByteValue() {
        // 'Z' is 0x5A, 'a' is 0x61, and 0xE9 is above 0x7F, so it must sort last.
        Map<String, BValue> entries = new LinkedHashMap<>();
        entries.put("é", new BInteger(3));
        entries.put("a", new BInteger(2));
        entries.put("Z", new BInteger(1));
        assertArrayEquals(ascii("d1:Zi1e1:ai2e1:éi3ee"), Bencode.encode(new BDict(entries)));
    }

    @Test
    void roundTripsCanonicalInputByteForByte() {
        String[] samples = {
            "4:spam", "i-3e", "i0e", "le", "de", "d3:cow3:moo4:spam4:eggse", "d4:spaml1:a1:bee"
        };
        for (String sample : samples) {
            assertArrayEquals(ascii(sample), Bencode.encode(Bencode.decode(ascii(sample))), sample);
        }
    }

    @Test
    void reencodingUnsortedDictionaryProducesCanonicalForm() {
        byte[] unsorted = ascii("d4:spam4:eggs3:cow3:mooe");
        assertArrayEquals(ascii("d3:cow3:moo4:spam4:eggse"), Bencode.encode(Bencode.decode(unsorted)));
    }

    @Test
    void roundTripsBinaryStrings() {
        byte[] input = {'3', ':', 0x00, (byte) 0xFF, 'x'};
        assertArrayEquals(input, Bencode.encode(Bencode.decode(input)));
    }

    @Test
    void rejectsDictKeysOutsideLatin1() {
        Map<String, BValue> entries = Map.of("€", new BInteger(1));
        assertThrows(IllegalArgumentException.class, () -> new BDict(entries));
    }

    @Test
    void rejectsNullDictValues() {
        Map<String, BValue> entries = new HashMap<>();
        entries.put("a", null);
        assertThrows(NullPointerException.class, () -> new BDict(entries));
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
