package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.util.BitSet;

/**
 * Collects the blocks of one piece as they arrive, then checks the whole piece against its hash.
 * Blocks are {@link #BLOCK_SIZE} bytes, except possibly the last one of the piece.
 */
final class PieceBuffer {

    /** The usual request size. Most clients accept no more than 16 KiB per request. */
    static final int BLOCK_SIZE = 16 * 1024;

    private final int pieceIndex;
    private final byte[] data;
    private final int blockCount;
    private final BitSet received;

    PieceBuffer(int pieceIndex, int length) {
        this.pieceIndex = pieceIndex;
        this.data = new byte[length];
        this.blockCount = (length + BLOCK_SIZE - 1) / BLOCK_SIZE;
        this.received = new BitSet(blockCount);
    }

    /**
     * Stores a block. Only block-aligned blocks of the expected size are accepted, because
     * those are the only ones we ask for.
     *
     * @throws DownloadException if the block does not fit the piece layout
     */
    void add(int begin, byte[] block) throws DownloadException {
        if (begin % BLOCK_SIZE != 0 || begin >= data.length) {
            throw new DownloadException("piece " + pieceIndex + ": block at offset " + begin + " is not on a block boundary");
        }
        int expected = Math.min(BLOCK_SIZE, data.length - begin);
        if (block.length != expected) {
            throw new DownloadException("piece " + pieceIndex + ": block at offset " + begin
                    + " has " + block.length + " bytes, expected " + expected);
        }
        System.arraycopy(block, 0, data, begin, block.length);
        received.set(begin / BLOCK_SIZE);
    }

    int blockCount() {
        return blockCount;
    }

    boolean isComplete() {
        return received.cardinality() == blockCount;
    }

    /**
     * Returns the piece bytes once they match {@code expected}.
     *
     * @throws DownloadException if the bytes do not match the hash from the torrent
     * @throws IllegalStateException if some blocks are still missing
     */
    byte[] verified(Sha1Hash expected) throws DownloadException {
        if (!isComplete()) {
            throw new IllegalStateException("piece " + pieceIndex + " is missing blocks");
        }
        if (!Sha1Hash.of(data).equals(expected)) {
            throw new DownloadException("piece " + pieceIndex + " failed its hash check");
        }
        return data.clone();
    }
}
