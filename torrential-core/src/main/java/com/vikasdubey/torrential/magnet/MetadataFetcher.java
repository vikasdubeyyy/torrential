package com.vikasdubey.torrential.magnet;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerMessage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Map;

/**
 * Downloads a torrent's info dictionary from one peer (BEP 9, the {@code ut_metadata} extension).
 * A magnet link has only the info-hash, so this is how the rest of the torrent is learned.
 *
 * <p>The peer's metadata is untrusted. The assembled dictionary is accepted only if its SHA-1
 * matches the info-hash from the magnet link.
 */
public final class MetadataFetcher {

    /** Metadata travels in pieces of this size. The last piece may be shorter. */
    static final int PIECE_SIZE = 16 * 1024;

    /** A larger announced size is refused, so a hostile peer cannot make us allocate without limit. */
    static final int MAX_METADATA_SIZE = 4 * 1024 * 1024;

    /** The extension ID we ask peers to use for metadata. Peers reply with this ID. */
    static final int OUR_METADATA_ID = 1;

    private static final int EXTENDED_HANDSHAKE = 0;
    private static final int MSG_REQUEST = 0;
    private static final int MSG_DATA = 1;
    private static final int MSG_REJECT = 2;

    private MetadataFetcher() {}

    /**
     * Fetches and verifies the info dictionary. The connection must have been opened with extension
     * support, and the caller owns it.
     *
     * @return the raw bytes of the info dictionary, which hash to {@code infoHash}
     * @throws IOException if the peer does not support metadata, rejects a request, sends bad data, or runs out of time
     */
    public static byte[] fetch(PeerConnection peer, Sha1Hash infoHash, Duration timeout) throws IOException {
        if (!peer.remoteHandshake().supportsExtensionProtocol()) {
            throw new IOException("peer does not support the extension protocol");
        }
        long deadline = System.nanoTime() + timeout.toNanos();

        BDict ours = new BDict(Map.of("m", new BDict(Map.of("ut_metadata", new BInteger(OUR_METADATA_ID)))));
        peer.send(new PeerMessage.Extended(EXTENDED_HANDSHAKE, Bencode.encode(ours)));

        // The peer's extended handshake tells us which ID it uses for metadata, and how big the metadata is.
        BDict theirs = nextHandshake(peer, deadline);
        int peerMetadataId = intAt(dictAt(theirs, "m"), "ut_metadata");
        if (peerMetadataId <= 0) {
            throw new IOException("peer does not offer metadata transfer");
        }
        long size = intAt(theirs, "metadata_size");
        if (size <= 0 || size > MAX_METADATA_SIZE) {
            throw new IOException("peer announced metadata of " + size + " bytes, which is out of range");
        }

        int pieces = (int) ((size + PIECE_SIZE - 1) / PIECE_SIZE);
        for (int piece = 0; piece < pieces; piece++) {
            peer.send(new PeerMessage.Extended(peerMetadataId, Bencode.encode(request(piece))));
        }

        byte[][] blocks = new byte[pieces][];
        int received = 0;
        while (received < pieces) {
            PeerMessage message = next(peer, deadline);
            if (!(message instanceof PeerMessage.Extended extended) || extended.extendedId() != OUR_METADATA_ID) {
                continue;
            }
            Bencode.Prefix header = Bencode.decodePrefix(extended.payload());
            if (!(header.value() instanceof BDict dict)) {
                throw new IOException("metadata message is not a dictionary");
            }
            int type = intAt(dict, "msg_type");
            int piece = intAt(dict, "piece");
            if (type == MSG_REJECT) {
                throw new IOException("peer rejected metadata piece " + piece);
            }
            if (type != MSG_DATA || piece < 0 || piece >= pieces) {
                throw new IOException("unexpected metadata message: type " + type + ", piece " + piece);
            }
            byte[] data = new byte[extended.payload().length - header.length()];
            System.arraycopy(extended.payload(), header.length(), data, 0, data.length);
            if (data.length != expectedPieceSize(size, piece)) {
                throw new IOException("metadata piece " + piece + " has " + data.length + " bytes");
            }
            if (blocks[piece] == null) {
                blocks[piece] = data;
                received++;
            }
        }

        ByteArrayOutputStream info = new ByteArrayOutputStream();
        for (byte[] block : blocks) {
            info.writeBytes(block);
        }
        byte[] assembled = info.toByteArray();
        if (!Sha1Hash.of(assembled).equals(infoHash)) {
            throw new IOException("downloaded metadata failed the info-hash check");
        }
        return assembled;
    }

    /** Size of one metadata piece: full, except possibly the last. */
    static int expectedPieceSize(long totalSize, int piece) {
        long start = (long) piece * PIECE_SIZE;
        return (int) Math.min(PIECE_SIZE, totalSize - start);
    }

    private static BDict request(int piece) {
        return new BDict(Map.of(
                "msg_type", new BInteger(MSG_REQUEST),
                "piece", new BInteger(piece)));
    }

    private static BDict nextHandshake(PeerConnection peer, long deadline) throws IOException {
        while (true) {
            PeerMessage message = next(peer, deadline);
            if (message instanceof PeerMessage.Extended extended && extended.extendedId() == EXTENDED_HANDSHAKE) {
                Bencode.Prefix handshake = Bencode.decodePrefix(extended.payload());
                if (handshake.value() instanceof BDict dict) {
                    return dict;
                }
                throw new ProtocolException("extended handshake is not a dictionary");
            }
        }
    }

    /** Reads one message, giving up when the deadline passes. */
    private static PeerMessage next(PeerConnection peer, long deadline) throws IOException {
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new SocketTimeoutException("peer did not send its metadata in time");
            }
            PeerMessage message = peer.receive(Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(1).toNanos())));
            if (message != null) {
                return message;
            }
        }
    }

    private static BDict dictAt(BDict dict, String key) throws IOException {
        BValue value = dict.entries().get(key);
        if (value instanceof BDict nested) {
            return nested;
        }
        throw new IOException("extended handshake has no '" + key + "' dictionary");
    }

    private static int intAt(BDict dict, String key) throws IOException {
        BValue value = dict.entries().get(key);
        if (value instanceof BInteger integer && integer.value() >= Integer.MIN_VALUE
                && integer.value() <= Integer.MAX_VALUE) {
            return (int) integer.value();
        }
        return 0;
    }
}
