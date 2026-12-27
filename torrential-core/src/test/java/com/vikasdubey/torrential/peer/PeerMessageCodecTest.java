package com.vikasdubey.torrential.peer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.peer.PeerMessage.Bitfield;
import com.vikasdubey.torrential.peer.PeerMessage.Cancel;
import com.vikasdubey.torrential.peer.PeerMessage.Choke;
import com.vikasdubey.torrential.peer.PeerMessage.Have;
import com.vikasdubey.torrential.peer.PeerMessage.Interested;
import com.vikasdubey.torrential.peer.PeerMessage.KeepAlive;
import com.vikasdubey.torrential.peer.PeerMessage.NotInterested;
import com.vikasdubey.torrential.peer.PeerMessage.Piece;
import com.vikasdubey.torrential.peer.PeerMessage.Request;
import com.vikasdubey.torrential.peer.PeerMessage.Unchoke;
import com.vikasdubey.torrential.peer.PeerMessage.Unknown;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.ProtocolException;
import org.junit.jupiter.api.Test;

class PeerMessageCodecTest {

    @Test
    void keepAliveIsFourZeroBytes() {
        assertArrayEquals(bytes(0, 0, 0, 0), PeerMessageCodec.encode(new KeepAlive()));
    }

    @Test
    void encodesFixedSizeMessages() {
        assertArrayEquals(bytes(0, 0, 0, 1, 0), PeerMessageCodec.encode(new Choke()));
        assertArrayEquals(bytes(0, 0, 0, 1, 1), PeerMessageCodec.encode(new Unchoke()));
        assertArrayEquals(bytes(0, 0, 0, 1, 2), PeerMessageCodec.encode(new Interested()));
        assertArrayEquals(bytes(0, 0, 0, 1, 3), PeerMessageCodec.encode(new NotInterested()));
    }

    @Test
    void encodesHaveWithBigEndianIndex() {
        assertArrayEquals(bytes(0, 0, 0, 5, 4, 1, 2, 3, 4), PeerMessageCodec.encode(new Have(0x01020304)));
    }

    @Test
    void encodesRequestAndCancel() {
        assertArrayEquals(bytes(0, 0, 0, 13, 6, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 3),
                PeerMessageCodec.encode(new Request(1, 2, 3)));
        assertArrayEquals(bytes(0, 0, 0, 13, 8, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 3),
                PeerMessageCodec.encode(new Cancel(1, 2, 3)));
    }

    @Test
    void encodesPieceWithItsBlock() {
        assertArrayEquals(bytes(0, 0, 0, 11, 7, 0, 0, 0, 7, 0, 0, 0, 16, 9, 8),
                PeerMessageCodec.encode(new Piece(7, 16, new byte[] {9, 8})));
    }

    @Test
    void encodesBitfieldAsRawBytes() {
        assertArrayEquals(bytes(0, 0, 0, 3, 5, 0xFF, 0x80), PeerMessageCodec.encode(new Bitfield(bytes(0xFF, 0x80))));
    }

    @Test
    void roundTripsEveryMessageType() throws IOException {
        PeerMessage[] messages = {
            new KeepAlive(), new Choke(), new Unchoke(), new Interested(), new NotInterested(),
            new Have(42), new Bitfield(bytes(0xAA, 0x0F)), new Request(3, 16384, 16384),
            new Piece(3, 0, bytes(1, 2, 3, 4)), new Cancel(3, 16384, 16384),
            new Unknown(42, bytes(9, 9)),
        };
        for (PeerMessage message : messages) {
            assertEquals(message, PeerMessageCodec.read(reader(PeerMessageCodec.encode(message))), message.toString());
        }
    }

    @Test
    void readsBackToBackFramesFromOneStream() throws IOException {
        byte[] stream = concat(
                PeerMessageCodec.encode(new Unchoke()),
                PeerMessageCodec.encode(new KeepAlive()),
                PeerMessageCodec.encode(new Have(7)));
        DataInputStream in = reader(stream);

        assertEquals(new Unchoke(), PeerMessageCodec.read(in));
        assertEquals(new KeepAlive(), PeerMessageCodec.read(in));
        assertEquals(new Have(7), PeerMessageCodec.read(in));
        assertThrows(EOFException.class, () -> PeerMessageCodec.read(in));
    }

    @Test
    void encodesExtendedMessagesWithTheirIdAndExtensionId() {
        assertArrayEquals(bytes(0, 0, 0, 4, 20, 1, 9, 9),
                PeerMessageCodec.encode(new PeerMessage.Extended(1, bytes(9, 9))));
    }

    @Test
    void roundTripsExtendedMessages() throws IOException {
        PeerMessage message = new PeerMessage.Extended(0, bytes(100, 101, 102));
        assertEquals(message, PeerMessageCodec.read(reader(PeerMessageCodec.encode(message))));
    }

    @Test
    void rejectsAnExtendedMessageWithNoExtensionId() {
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 1, 20))));
    }

    @Test
    void keepsUnknownIdsSoCallersCanIgnoreThem() throws IOException {
        assertEquals(new Unknown(42, bytes(1, 2)), PeerMessageCodec.read(reader(bytes(0, 0, 0, 3, 42, 1, 2))));
    }

    @Test
    void rejectsLengthAboveTheLimit() {
        DataInputStream oversized = reader(bytes(0x80, 0, 0, 0));
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(oversized));

        DataInputStream justOver = reader(bytes(0, 4, 0, 1));  // one byte past MAX_LENGTH
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(justOver));
    }

    @Test
    void rejectsFixedSizeMessagesWithWrongPayloadLength() {
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 3, 0, 1, 1))));
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 3, 4, 1, 1))));
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 12, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))));
        assertThrows(ProtocolException.class, () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 12, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))));
    }

    @Test
    void rejectsPieceWithoutItsHeader() {
        assertThrows(ProtocolException.class,
                () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 8, 7, 0, 0, 0, 0, 0, 0, 0))));
    }

    @Test
    void rejectsNegativeIndexOrOffset() {
        // 0xFFFFFFFF is -1 as a Java int, which is out of range for an index.
        assertThrows(ProtocolException.class,
                () -> PeerMessageCodec.read(reader(bytes(0, 0, 0, 5, 4, 0xFF, 0xFF, 0xFF, 0xFF))));
    }

    @Test
    void rejectsStreamThatEndsMidFrame() {
        DataInputStream truncated = reader(bytes(0, 0, 0, 5, 4, 1));
        assertThrows(EOFException.class, () -> PeerMessageCodec.read(truncated));
    }

    @Test
    void refusesToEncodeAMessageLargerThanTheLimit() {
        byte[] huge = new byte[PeerMessageCodec.MAX_LENGTH];
        assertThrows(IllegalArgumentException.class, () -> PeerMessageCodec.encode(new Piece(0, 0, huge)));
    }

    @Test
    void bitfieldAcceptsAnyLengthAndKeepsItsBytes() throws IOException {
        Bitfield bitfield = (Bitfield) PeerMessageCodec.read(reader(bytes(0, 0, 0, 4, 5, 1, 2, 3)));
        assertArrayEquals(bytes(1, 2, 3), bitfield.bits());
        assertTrue(bitfield.toString().contains("3 bytes"));
    }

    private static DataInputStream reader(byte[] data) {
        return new DataInputStream(new ByteArrayInputStream(data));
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }
}
