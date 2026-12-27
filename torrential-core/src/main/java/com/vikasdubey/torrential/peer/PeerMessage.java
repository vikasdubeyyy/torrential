package com.vikasdubey.torrential.peer;

import java.util.Arrays;

/**
 * Messages exchanged after the handshake (BEP 3). Each record is one message type.
 * Field names follow the spec. Piece indexes, offsets, and lengths are unsigned 32-bit
 * values on the wire, held here as non-negative {@code int}s.
 */
public sealed interface PeerMessage {

    /** A zero-length frame that keeps the connection alive. */
    record KeepAlive() implements PeerMessage {}

    record Choke() implements PeerMessage {}

    record Unchoke() implements PeerMessage {}

    record Interested() implements PeerMessage {}

    record NotInterested() implements PeerMessage {}

    /** The peer now has the piece with this index. */
    record Have(int pieceIndex) implements PeerMessage {}

    /** The pieces the peer has, one bit per piece, high bit first. Spare bits are not checked here. */
    record Bitfield(byte[] bits) implements PeerMessage {

        public Bitfield {
            bits = bits.clone();
        }

        /** Returns a copy, so callers cannot change this message. */
        @Override
        public byte[] bits() {
            return bits.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Bitfield other && Arrays.equals(bits, other.bits);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bits);
        }

        @Override
        public String toString() {
            return "Bitfield[" + bits.length + " bytes]";
        }
    }

    /** Asks for {@code length} bytes of a piece, starting at {@code begin}. */
    record Request(int pieceIndex, int begin, int length) implements PeerMessage {}

    /** The bytes requested earlier, starting at {@code begin} within the piece. */
    record Piece(int pieceIndex, int begin, byte[] block) implements PeerMessage {

        public Piece {
            block = block.clone();
        }

        /** Returns a copy, so callers cannot change this message. */
        @Override
        public byte[] block() {
            return block.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Piece other
                    && pieceIndex == other.pieceIndex
                    && begin == other.begin
                    && Arrays.equals(block, other.block);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * pieceIndex + begin) + Arrays.hashCode(block);
        }

        @Override
        public String toString() {
            return "Piece[index=" + pieceIndex + ", begin=" + begin + ", " + block.length + " bytes]";
        }
    }

    /** Withdraws an earlier {@link Request}. */
    record Cancel(int pieceIndex, int begin, int length) implements PeerMessage {}

    /**
     * An extension message (BEP 10, message ID 20). The first payload byte names the extension:
     * 0 is the extension handshake, and other IDs are whatever each side agreed in that handshake.
     */
    record Extended(int extendedId, byte[] payload) implements PeerMessage {

        public Extended {
            payload = payload.clone();
        }

        /** Returns a copy, so callers cannot change this message. */
        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Extended other && extendedId == other.extendedId && Arrays.equals(payload, other.payload);
        }

        @Override
        public int hashCode() {
            return 31 * extendedId + Arrays.hashCode(payload);
        }

        @Override
        public String toString() {
            return "Extended[id=" + extendedId + ", " + payload.length + " bytes]";
        }
    }

    /**
     * A message ID this client does not implement, such as one from an extension. The spec
     * says to ignore these, so they are kept as they are for the caller to skip.
     */
    record Unknown(int id, byte[] payload) implements PeerMessage {

        public Unknown {
            payload = payload.clone();
        }

        /** Returns a copy, so callers cannot change this message. */
        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Unknown other && id == other.id && Arrays.equals(payload, other.payload);
        }

        @Override
        public int hashCode() {
            return 31 * id + Arrays.hashCode(payload);
        }

        @Override
        public String toString() {
            return "Unknown[id=" + id + ", " + payload.length + " bytes]";
        }
    }
}
