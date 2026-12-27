package com.vikasdubey.torrential.bencode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** Writes bencode in canonical form: dictionary keys sorted by byte value. */
final class BencodeEncoder {

    private BencodeEncoder() {}

    static void encode(BValue value, ByteArrayOutputStream out) {
        switch (value) {
            case BString string -> writeString(string.bytes(), out);
            case BInteger integer -> writeAscii("i" + integer.value() + "e", out);
            case BList list -> {
                out.write('l');
                for (BValue item : list.items()) {
                    encode(item, out);
                }
                out.write('e');
            }
            case BDict dict -> {
                out.write('d');
                // Keys are ISO-8859-1, so String order equals unsigned byte order.
                for (Map.Entry<String, BValue> entry : new TreeMap<>(dict.entries()).entrySet()) {
                    writeString(entry.getKey().getBytes(StandardCharsets.ISO_8859_1), out);
                    encode(entry.getValue(), out);
                }
                out.write('e');
            }
        }
    }

    private static void writeString(byte[] bytes, ByteArrayOutputStream out) {
        writeAscii(bytes.length + ":", out);
        out.writeBytes(bytes);
    }

    private static void writeAscii(String text, ByteArrayOutputStream out) {
        out.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
    }
}
