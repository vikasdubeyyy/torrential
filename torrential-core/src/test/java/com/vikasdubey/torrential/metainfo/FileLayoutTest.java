package com.vikasdubey.torrential.metainfo;

import static com.vikasdubey.torrential.metainfo.Fixtures.DEBIAN_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.vikasdubey.torrential.metainfo.FileLayout.Segment;
import java.util.List;
import org.junit.jupiter.api.Test;

class FileLayoutTest {

    /**
     * Multi-file fixture, 16-byte pieces, 40 bytes in total:
     * readme.txt [0, 10), dir/data.bin [10, 35), dir/empty.txt [35, 35), dir/sub/last.txt [35, 40).
     */
    private static FileLayout multiFileLayout() {
        return FileLayout.of(TorrentParser.parse(Fixtures.torrent("fixture-multi.torrent")).info());
    }

    @Test
    void pieceCountAndLengthsOfShortLastPiece() {
        FileLayout layout = multiFileLayout();

        assertEquals(3, layout.pieceCount());
        assertEquals(40L, layout.totalLength());
        assertEquals(16, layout.pieceLength(0));
        assertEquals(16, layout.pieceLength(1));
        assertEquals(8, layout.pieceLength(2));
        assertEquals(32L, layout.pieceOffset(2));
    }

    @Test
    void firstPieceSpansTwoFiles() {
        assertEquals(List.of(
                new Segment(0, 0, 10),
                new Segment(1, 0, 6)), multiFileLayout().pieceSegments(0));
    }

    @Test
    void middlePieceInsideOneFile() {
        assertEquals(List.of(new Segment(1, 6, 16)), multiFileLayout().pieceSegments(1));
    }

    @Test
    void lastPieceSkipsEmptyFileAndEndsInLastFile() {
        assertEquals(List.of(
                new Segment(1, 22, 3),
                new Segment(3, 0, 5)), multiFileLayout().pieceSegments(2));
    }

    @Test
    void rangeWithinOneFileYieldsOneSegment() {
        assertEquals(List.of(new Segment(1, 5, 10)), multiFileLayout().segments(15, 10));
    }

    @Test
    void zeroLengthRangeYieldsNothing() {
        assertEquals(List.of(), multiFileLayout().segments(20, 0));
    }

    @Test
    void rangeCoveringEverythingYieldsEveryNonEmptyFileInOrder() {
        assertEquals(List.of(
                new Segment(0, 0, 10),
                new Segment(1, 0, 25),
                new Segment(3, 0, 5)), multiFileLayout().segments(0, 40));
    }

    @Test
    void rangeOutsideTorrentIsRejected() {
        FileLayout layout = multiFileLayout();
        assertThrows(IndexOutOfBoundsException.class, () -> layout.segments(35, 6));
        assertThrows(IndexOutOfBoundsException.class, () -> layout.segments(-1, 1));
    }

    @Test
    void pieceIndexOutOfRangeIsRejected() {
        FileLayout layout = multiFileLayout();
        assertThrows(IndexOutOfBoundsException.class, () -> layout.pieceLength(3));
        assertThrows(IndexOutOfBoundsException.class, () -> layout.pieceSegments(-1));
    }

    @Test
    void debianLayoutHasNoShortLastPiece() {
        // 3024 pieces of 262144 bytes exactly fill 792723456 bytes.
        FileLayout layout = FileLayout.of(TorrentParser.parse(Fixtures.torrent(DEBIAN_NAME + ".torrent")).info());

        assertEquals(3024, layout.pieceCount());
        assertEquals(262144, layout.pieceLength(0));
        assertEquals(262144, layout.pieceLength(3023));
        assertEquals(List.of(new Segment(0, 3023L * 262144, 262144)), layout.pieceSegments(3023));
    }
}
