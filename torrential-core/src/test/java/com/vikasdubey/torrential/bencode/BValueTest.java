package com.vikasdubey.torrential.bencode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BValueTest {

    @Test
    void stringEqualityComparesBytes() {
        BString a = new BString("ab".getBytes(StandardCharsets.US_ASCII));
        BString b = new BString("ab".getBytes(StandardCharsets.US_ASCII));
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(a, new BString("abc".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void stringIsDefensivelyCopiedOnConstructionAndAccess() {
        byte[] source = "abc".getBytes(StandardCharsets.US_ASCII);
        BString value = new BString(source);

        source[0] = 'z';
        assertEquals("abc", value.asString());

        value.bytes()[0] = 'z';
        assertEquals("abc", value.asString());
    }

    @Test
    void listIsImmutable() {
        List<BValue> mutable = new ArrayList<>(List.of(new BInteger(1)));
        BList list = new BList(mutable);

        mutable.add(new BInteger(2));
        assertEquals(1, list.items().size());
        assertThrows(UnsupportedOperationException.class, () -> list.items().add(new BInteger(3)));
    }
}
