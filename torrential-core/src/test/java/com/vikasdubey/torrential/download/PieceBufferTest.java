package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import org.junit.jupiter.api.Test;

class PieceBufferTest {

    private static final int BLOCK = PieceBuffer.BLOCK_SIZE;

    /** 40000 bytes is three blocks: 16384, 16384, and 7232. */
    private static final int LENGTH = 40000;

    private static byte[] pieceData() {
        byte[] data = new byte[LENGTH];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31);
        }
        return data;
    }

    @Test
    void assemblesBlocksAndReturnsVerifiedBytes() throws DownloadException {
        byte[] data = pieceData();
        PieceBuffer buffer = new PieceBuffer(0, LENGTH);
        assertEquals(3, buffer.blockCount());

        buffer.add(0, slice(data, 0, BLOCK));
        buffer.add(BLOCK, slice(data, BLOCK, BLOCK));
        assertFalse(buffer.isComplete());
        buffer.add(2 * BLOCK, slice(data, 2 * BLOCK, LENGTH - 2 * BLOCK));

        assertTrue(buffer.isComplete());
        assertArrayEquals(data, buffer.verified(Sha1Hash.of(data)));
    }

    @Test
    void acceptsBlocksInAnyOrder() throws DownloadException {
        byte[] data = pieceData();
        PieceBuffer buffer = new PieceBuffer(0, LENGTH);
        buffer.add(2 * BLOCK, slice(data, 2 * BLOCK, LENGTH - 2 * BLOCK));
        buffer.add(0, slice(data, 0, BLOCK));
        buffer.add(BLOCK, slice(data, BLOCK, BLOCK));

        assertArrayEquals(data, buffer.verified(Sha1Hash.of(data)));
    }

    @Test
    void rejectsHashMismatch() throws DownloadException {
        byte[] data = pieceData();
        Sha1Hash expected = Sha1Hash.of(data);
        byte[] corrupted = data.clone();
        corrupted[100] ^= 1;

        PieceBuffer buffer = new PieceBuffer(7, LENGTH);
        buffer.add(0, slice(corrupted, 0, BLOCK));
        buffer.add(BLOCK, slice(corrupted, BLOCK, BLOCK));
        buffer.add(2 * BLOCK, slice(corrupted, 2 * BLOCK, LENGTH - 2 * BLOCK));

        DownloadException e = assertThrows(DownloadException.class, () -> buffer.verified(expected));
        assertTrue(e.getMessage().contains("hash"), e.getMessage());
    }

    @Test
    void rejectsMisalignedBlock() {
        PieceBuffer buffer = new PieceBuffer(0, LENGTH);
        assertThrows(DownloadException.class, () -> buffer.add(100, new byte[BLOCK]));
    }

    @Test
    void rejectsBlockOfTheWrongSize() {
        PieceBuffer buffer = new PieceBuffer(0, LENGTH);
        assertThrows(DownloadException.class, () -> buffer.add(0, new byte[10]));
        assertThrows(DownloadException.class, () -> buffer.add(2 * BLOCK, new byte[BLOCK]));
    }

    @Test
    void rejectsBlockBeyondThePiece() {
        PieceBuffer buffer = new PieceBuffer(0, LENGTH);
        assertThrows(DownloadException.class, () -> buffer.add(LENGTH, new byte[1]));
    }

    @Test
    void verifyingAnIncompletePieceIsAnError() {
        PieceBuffer buffer = new PieceBuffer(0, LENGTH);
        assertThrows(IllegalStateException.class, () -> buffer.verified(Sha1Hash.of(new byte[LENGTH])));
    }

    private static byte[] slice(byte[] data, int start, int length) {
        return java.util.Arrays.copyOfRange(data, start, start + length);
    }
}
