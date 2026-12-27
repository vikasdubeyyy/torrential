package com.vikasdubey.torrential.metainfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Maps the torrent's byte stream onto its files. Files are laid end to end in the
 * order given in {@link TorrentInfo#files()}. A piece can span several files, and a
 * file can span several pieces.
 *
 * <p>Each file's start offset is precomputed, so lookups are a binary search.
 * Instances are immutable.
 */
public final class FileLayout {

    /**
     * A contiguous part of one file.
     *
     * @param fileIndex index into {@link TorrentInfo#files()}
     * @param fileOffset where the part starts within that file
     * @param length number of bytes in the part
     */
    public record Segment(int fileIndex, long fileOffset, long length) {}

    private final TorrentInfo info;
    private final long[] fileStarts;
    private final long totalLength;

    private FileLayout(TorrentInfo info) {
        this.info = info;
        this.fileStarts = new long[info.files().size()];
        long offset = 0;
        for (int i = 0; i < fileStarts.length; i++) {
            fileStarts[i] = offset;
            offset += info.files().get(i).length();
        }
        this.totalLength = offset;
    }

    public static FileLayout of(TorrentInfo info) {
        return new FileLayout(info);
    }

    public TorrentInfo info() {
        return info;
    }

    public int pieceCount() {
        return info.pieceCount();
    }

    public long totalLength() {
        return totalLength;
    }

    public TorrentFile file(int index) {
        return info.files().get(index);
    }

    /** Byte offset in the torrent's stream where the piece starts. */
    public long pieceOffset(int index) {
        checkPiece(index);
        return (long) index * info.pieceLength();
    }

    /** Size of the piece. Every piece has the nominal length except possibly the last one. */
    public int pieceLength(int index) {
        checkPiece(index);
        return (int) Math.min(info.pieceLength(), totalLength - pieceOffset(index));
    }

    /** The files a piece covers, in order. */
    public List<Segment> pieceSegments(int index) {
        return segments(pieceOffset(index), pieceLength(index));
    }

    /**
     * The files covered by the byte range {@code [offset, offset + length)}, in order.
     * Empty files contribute no segments.
     *
     * @throws IndexOutOfBoundsException if the range extends outside the torrent
     */
    public List<Segment> segments(long offset, long length) {
        if (offset < 0 || length < 0 || length > totalLength - offset) {
            throw new IndexOutOfBoundsException(
                    "range [" + offset + ", " + offset + " + " + length + ") is outside 0.." + totalLength);
        }
        List<Segment> result = new ArrayList<>();
        int file = fileIndexAt(offset);
        long position = offset;
        long remaining = length;
        while (remaining > 0) {
            long fileOffset = position - fileStarts[file];
            long take = Math.min(info.files().get(file).length() - fileOffset, remaining);
            if (take > 0) {
                result.add(new Segment(file, fileOffset, take));
                position += take;
                remaining -= take;
            }
            file++;
        }
        return result;
    }

    /**
     * Index of the file containing {@code offset}. When several empty files start at the
     * same offset, this returns the last one of them, which is the one that actually holds data.
     */
    private int fileIndexAt(long offset) {
        int lo = 0;
        int hi = fileStarts.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (fileStarts[mid] <= offset) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return Math.max(lo - 1, 0);
    }

    private void checkPiece(int index) {
        if (index < 0 || index >= pieceCount()) {
            throw new IndexOutOfBoundsException("piece " + index + " is outside 0.." + (pieceCount() - 1));
        }
    }
}
