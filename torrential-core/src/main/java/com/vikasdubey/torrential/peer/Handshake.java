package com.vikasdubey.torrential.peer;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.net.ProtocolException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The 68-byte handshake that opens every peer connection (BEP 3):
 * {@code <pstrlen=19><"BitTorrent protocol"><8 reserved bytes><info-hash><peer-id>}.
 *
 * @param reserved the 8 reserved bytes as a big-endian long; bit flags such as the extension bit live here
 * @param infoHash the torrent the sender is talking about
 * @param peerId the sender's peer ID
 */
public record Handshake(long reserved, Sha1Hash infoHash, PeerId peerId) {

    public static final int LENGTH = 68;

    private static final byte[] PROTOCOL = "BitTorrent protocol".getBytes(StandardCharsets.US_ASCII);
    private static final int RESERVED_OFFSET = 20;
    private static final int INFO_HASH_OFFSET = 28;
    private static final int PEER_ID_OFFSET = 48;

    /** Bit 0x10 of reserved byte 5 advertises the extension protocol (BEP 10). */
    private static final long EXTENSION_BIT = 0x10L << 16;

    /** A handshake with no reserved bits set. */
    public static Handshake of(Sha1Hash infoHash, PeerId peerId) {
        return new Handshake(0L, infoHash, peerId);
    }

    /** A handshake that advertises the extension protocol (BEP 10), as needed for metadata exchange. */
    public static Handshake withExtensionProtocol(Sha1Hash infoHash, PeerId peerId) {
        return new Handshake(EXTENSION_BIT, infoHash, peerId);
    }

    public boolean supportsExtensionProtocol() {
        return (reserved & EXTENSION_BIT) != 0;
    }

    public byte[] encode() {
        byte[] out = new byte[LENGTH];
        out[0] = (byte) PROTOCOL.length;
        System.arraycopy(PROTOCOL, 0, out, 1, PROTOCOL.length);
        for (int i = 0; i < 8; i++) {
            out[RESERVED_OFFSET + i] = (byte) (reserved >>> (56 - 8 * i));
        }
        System.arraycopy(infoHash.bytes(), 0, out, INFO_HASH_OFFSET, Sha1Hash.LENGTH);
        System.arraycopy(peerId.bytes(), 0, out, PEER_ID_OFFSET, PeerId.LENGTH);
        return out;
    }

    /**
     * @throws ProtocolException if the bytes are not a BitTorrent v1 handshake
     */
    public static Handshake decode(byte[] data) throws ProtocolException {
        if (data.length != LENGTH) {
            throw new ProtocolException("handshake must be " + LENGTH + " bytes, got " + data.length);
        }
        if ((data[0] & 0xFF) != PROTOCOL.length || !Arrays.equals(data, 1, 1 + PROTOCOL.length, PROTOCOL, 0, PROTOCOL.length)) {
            throw new ProtocolException("peer does not speak the BitTorrent protocol");
        }
        long reserved = 0;
        for (int i = 0; i < 8; i++) {
            reserved = (reserved << 8) | (data[RESERVED_OFFSET + i] & 0xFF);
        }
        return new Handshake(
                reserved,
                new Sha1Hash(Arrays.copyOfRange(data, INFO_HASH_OFFSET, INFO_HASH_OFFSET + Sha1Hash.LENGTH)),
                new PeerId(Arrays.copyOfRange(data, PEER_ID_OFFSET, PEER_ID_OFFSET + PeerId.LENGTH)));
    }
}
