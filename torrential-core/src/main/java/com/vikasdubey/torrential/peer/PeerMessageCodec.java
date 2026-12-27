package com.vikasdubey.torrential.peer;

import java.io.DataInput;
import java.io.IOException;
import java.net.ProtocolException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * Framing for peer messages: a 4-byte big-endian length, then a 1-byte ID, then the payload.
 * The length counts the ID and the payload, and a length of 0 is a keep-alive.
 */
final class PeerMessageCodec {

    /**
     * The largest frame we accept, counting the ID. Covers a 16 KiB block with its header,
     * plus room for larger blocks and big bitfields. Without a limit, a hostile length prefix
     * could make us allocate up to 2 GiB.
     */
    static final int MAX_LENGTH = 256 * 1024;

    private static final int ID_CHOKE = 0;
    private static final int ID_UNCHOKE = 1;
    private static final int ID_INTERESTED = 2;
    private static final int ID_NOT_INTERESTED = 3;
    private static final int ID_HAVE = 4;
    private static final int ID_BITFIELD = 5;
    private static final int ID_REQUEST = 6;
    private static final int ID_PIECE = 7;
    private static final int ID_CANCEL = 8;
    private static final int ID_EXTENDED = 20;

    private static final Consumer<ByteBuffer> NOTHING = buffer -> { };

    private PeerMessageCodec() {}

    /**
     * Reads one complete frame from {@code in}.
     *
     * @throws java.io.EOFException if the stream ends in the middle of a frame
     * @throws ProtocolException if the frame is oversized or malformed for its message type
     */
    static PeerMessage read(DataInput in) throws IOException {
        return readAfter(in.readUnsignedByte(), in);
    }

    /**
     * Reads the rest of a frame whose first length byte has already been read. Splitting
     * the length this way lets a caller wait for the first byte with its own timeout, and
     * then read the rest without risk of cutting the frame in half.
     */
    static PeerMessage readAfter(int firstLengthByte, DataInput in) throws IOException {
        int length = (firstLengthByte << 24)
                | (in.readUnsignedByte() << 16)
                | (in.readUnsignedByte() << 8)
                | in.readUnsignedByte();
        if (length < 0 || length > MAX_LENGTH) {
            throw new ProtocolException("message length out of range: " + Integer.toUnsignedString(length));
        }
        if (length == 0) {
            return new PeerMessage.KeepAlive();
        }
        int id = in.readUnsignedByte();
        byte[] payload = new byte[length - 1];
        in.readFully(payload);
        return decode(id, payload);
    }

    /** Encodes one message as a complete frame, length prefix included. */
    static byte[] encode(PeerMessage message) {
        return switch (message) {
            case PeerMessage.KeepAlive m -> new byte[4];
            case PeerMessage.Choke m -> frame(ID_CHOKE, 0, NOTHING);
            case PeerMessage.Unchoke m -> frame(ID_UNCHOKE, 0, NOTHING);
            case PeerMessage.Interested m -> frame(ID_INTERESTED, 0, NOTHING);
            case PeerMessage.NotInterested m -> frame(ID_NOT_INTERESTED, 0, NOTHING);
            case PeerMessage.Have m -> frame(ID_HAVE, 4, b -> b.putInt(m.pieceIndex()));
            case PeerMessage.Bitfield m -> {
                byte[] bits = m.bits();
                yield frame(ID_BITFIELD, bits.length, b -> b.put(bits));
            }
            case PeerMessage.Request m -> frame(ID_REQUEST, 12,
                    b -> b.putInt(m.pieceIndex()).putInt(m.begin()).putInt(m.length()));
            case PeerMessage.Piece m -> {
                byte[] block = m.block();
                yield frame(ID_PIECE, 8 + block.length,
                        b -> b.putInt(m.pieceIndex()).putInt(m.begin()).put(block));
            }
            case PeerMessage.Cancel m -> frame(ID_CANCEL, 12,
                    b -> b.putInt(m.pieceIndex()).putInt(m.begin()).putInt(m.length()));
            case PeerMessage.Extended m -> {
                byte[] payload = m.payload();
                yield frame(ID_EXTENDED, 1 + payload.length, b -> b.put((byte) m.extendedId()).put(payload));
            }
            case PeerMessage.Unknown m -> {
                byte[] payload = m.payload();
                yield frame(m.id(), payload.length, b -> b.put(payload));
            }
        };
    }

    private static PeerMessage decode(int id, byte[] payload) throws ProtocolException {
        ByteBuffer buffer = ByteBuffer.wrap(payload);
        return switch (id) {
            case ID_CHOKE -> {
                requireLength(payload, 0, "choke");
                yield new PeerMessage.Choke();
            }
            case ID_UNCHOKE -> {
                requireLength(payload, 0, "unchoke");
                yield new PeerMessage.Unchoke();
            }
            case ID_INTERESTED -> {
                requireLength(payload, 0, "interested");
                yield new PeerMessage.Interested();
            }
            case ID_NOT_INTERESTED -> {
                requireLength(payload, 0, "not interested");
                yield new PeerMessage.NotInterested();
            }
            case ID_HAVE -> {
                requireLength(payload, 4, "have");
                yield new PeerMessage.Have(nonNegative(buffer.getInt(), "piece index"));
            }
            case ID_BITFIELD -> new PeerMessage.Bitfield(payload);
            case ID_REQUEST -> {
                requireLength(payload, 12, "request");
                yield new PeerMessage.Request(
                        nonNegative(buffer.getInt(), "piece index"),
                        nonNegative(buffer.getInt(), "offset"),
                        nonNegative(buffer.getInt(), "length"));
            }
            case ID_PIECE -> {
                if (payload.length < 8) {
                    throw new ProtocolException("piece message needs at least 8 payload bytes, got " + payload.length);
                }
                int index = nonNegative(buffer.getInt(), "piece index");
                int begin = nonNegative(buffer.getInt(), "offset");
                byte[] block = new byte[payload.length - 8];
                buffer.get(block);
                yield new PeerMessage.Piece(index, begin, block);
            }
            case ID_CANCEL -> {
                requireLength(payload, 12, "cancel");
                yield new PeerMessage.Cancel(
                        nonNegative(buffer.getInt(), "piece index"),
                        nonNegative(buffer.getInt(), "offset"),
                        nonNegative(buffer.getInt(), "length"));
            }
            case ID_EXTENDED -> {
                if (payload.length < 1) {
                    throw new ProtocolException("extended message needs at least its extension ID");
                }
                byte[] body = new byte[payload.length - 1];
                System.arraycopy(payload, 1, body, 0, body.length);
                yield new PeerMessage.Extended(payload[0] & 0xFF, body);
            }
            default -> new PeerMessage.Unknown(id, payload);
        };
    }

    private static byte[] frame(int id, int payloadLength, Consumer<ByteBuffer> payload) {
        if (1 + payloadLength > MAX_LENGTH) {
            throw new IllegalArgumentException("message of " + payloadLength + " payload bytes exceeds " + MAX_LENGTH);
        }
        ByteBuffer buffer = ByteBuffer.allocate(4 + 1 + payloadLength);
        buffer.putInt(1 + payloadLength).put((byte) id);
        payload.accept(buffer);
        return buffer.array();
    }

    private static void requireLength(byte[] payload, int expected, String name) throws ProtocolException {
        if (payload.length != expected) {
            throw new ProtocolException(name + " message must have " + expected
                    + " payload bytes, got " + payload.length);
        }
    }

    /** Values are unsigned on the wire. Anything above {@code Integer.MAX_VALUE} is treated as invalid. */
    private static int nonNegative(int value, String name) throws ProtocolException {
        if (value < 0) {
            throw new ProtocolException(name + " is out of range: " + Integer.toUnsignedString(value));
        }
        return value;
    }
}
