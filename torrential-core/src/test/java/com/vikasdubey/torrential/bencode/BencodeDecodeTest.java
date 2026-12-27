package com.vikasdubey.torrential.bencode;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BencodeDecodeTest {

    @Test
    void decodesStringFromBep3Example() {
        assertEquals(new BString(ascii("spam")), Bencode.decode(ascii("4:spam")));
    }

    @Test
    void decodesEmptyString() {
        assertEquals(new BString(new byte[0]), Bencode.decode(ascii("0:")));
    }

    @Test
    void decodesIntegers() {
        assertEquals(new BInteger(3), Bencode.decode(ascii("i3e")));
        assertEquals(new BInteger(-3), Bencode.decode(ascii("i-3e")));
        assertEquals(new BInteger(0), Bencode.decode(ascii("i0e")));
        assertEquals(new BInteger(Long.MAX_VALUE), Bencode.decode(ascii("i9223372036854775807e")));
        assertEquals(new BInteger(Long.MIN_VALUE), Bencode.decode(ascii("i-9223372036854775808e")));
    }

    @Test
    void decodesListFromBep3Example() {
        BList expected = new BList(List.of(new BString(ascii("spam")), new BString(ascii("eggs"))));
        assertEquals(expected, Bencode.decode(ascii("l4:spam4:eggse")));
    }

    @Test
    void decodesEmptyList() {
        assertEquals(new BList(List.of()), Bencode.decode(ascii("le")));
    }

    @Test
    void decodesDictFromBep3Example() {
        BDict expected = new BDict(Map.of(
                "cow", new BString(ascii("moo")),
                "spam", new BString(ascii("eggs"))));
        assertEquals(expected, Bencode.decode(ascii("d3:cow3:moo4:spam4:eggse")));
    }

    @Test
    void decodesNestedStructureFromBep3Example() {
        BDict expected = new BDict(Map.of(
                "spam", new BList(List.of(new BString(ascii("a")), new BString(ascii("b"))))));
        assertEquals(expected, Bencode.decode(ascii("d4:spaml1:a1:bee")));
    }

    @Test
    void keepsBinaryStringBytesIntact() {
        byte[] input = {'3', ':', 0x00, (byte) 0xFF, 'x'};
        assertArrayEquals(new byte[] {0x00, (byte) 0xFF, 'x'}, ((BString) Bencode.decode(input)).bytes());
    }

    @Test
    void acceptsDictKeysOutOfOrder() {
        BDict dict = (BDict) Bencode.decode(ascii("d4:spam4:eggs3:cow3:mooe"));
        assertEquals(2, dict.entries().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",                       // empty input
        "x",                      // unknown type byte
        "i3",                     // integer not terminated
        "ie",                     // integer with no digits
        "i-e",                    // sign with no digits
        "i03e",                   // leading zero
        "i-0e",                   // negative zero
        "i+3e",                   // explicit plus sign
        "i3.5e",                  // not an integer
        "i9223372036854775808e",  // overflows 64 bits
        "4:spa",                  // string shorter than its length prefix
        "04:spam",                // leading zero in length
        "-1:x",                   // negative length
        "3spam",                  // missing colon
        "l4:spam",                // list not terminated
        "d3:cow3:moo",            // dictionary not terminated
        "d3:cow",                 // key without value
        "di1ei2ee",               // non-string dictionary key
        "d1:a1:b1:a1:ce",         // duplicate key
        "i3eX",                   // trailing data
        "4:spam4:spam"            // two values where one was expected
    })
    void rejectsMalformedInput(String input) {
        assertThrows(BencodeException.class, () -> Bencode.decode(ascii(input)));
    }

    @Test
    void acceptsNestingAtTheDepthLimit() {
        assertDoesNotThrow(() -> {
            Bencode.decode(nestedLists(512));
        });
    }

    @Test
    void rejectsNestingBeyondTheDepthLimit() {
        assertThrows(BencodeException.class, () -> Bencode.decode(nestedLists(513)));
    }

    private static byte[] nestedLists(int depth) {
        return ascii("l".repeat(depth) + "e".repeat(depth));
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
