package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.PathRules;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;

/**
 * Reads and writes a torrent's pieces under an output directory. A piece that spans several
 * files is split across them, and parent directories are created as needed. Used by the
 * downloader to save pieces, by resume to check them, and by the seeder to send them.
 */
public final class PieceStore {

    private final FileLayout layout;
    private final Path root;

    public PieceStore(FileLayout layout, Path outputDirectory) {
        this.layout = layout;
        this.root = outputDirectory.toAbsolutePath().normalize();
    }

    /**
     * Writes one verified piece. Callers must only pass bytes that passed the hash check.
     *
     * @throws IllegalArgumentException if the byte count does not match the piece length
     */
    public void write(int pieceIndex, byte[] piece) throws IOException {
        if (piece.length != layout.pieceLength(pieceIndex)) {
            throw new IllegalArgumentException("piece " + pieceIndex + " must be " + layout.pieceLength(pieceIndex)
                    + " bytes, got " + piece.length);
        }
        int copied = 0;
        for (FileLayout.Segment segment : layout.pieceSegments(pieceIndex)) {
            Path file = fileOnDisk(segment.fileIndex());
            Files.createDirectories(file.getParent());
            int length = Math.toIntExact(segment.length());
            try (RandomAccessFile out = new RandomAccessFile(file.toFile(), "rw")) {
                out.seek(segment.fileOffset());
                out.write(piece, copied, length);
            }
            copied += length;
        }
    }

    /**
     * Reads a block of a piece that is already on disk. Used to answer peers' requests.
     *
     * @throws IOException if a file is missing or too short
     */
    public byte[] readBlock(int pieceIndex, int begin, int length) throws IOException {
        return readRange(layout.pieceOffset(pieceIndex) + begin, length);
    }

    /**
     * Reads a range of the torrent's byte stream, which may cross file boundaries.
     *
     * @throws IOException if a file is missing or too short
     */
    private byte[] readRange(long offset, int length) throws IOException {
        byte[] out = new byte[length];
        int copied = 0;
        for (FileLayout.Segment segment : layout.segments(offset, length)) {
            Path file = fileOnDisk(segment.fileIndex());
            int partLength = Math.toIntExact(segment.length());
            if (!Files.isRegularFile(file) || Files.size(file) < segment.fileOffset() + partLength) {
                throw new IOException("file is missing or too short: " + file);
            }
            try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
                in.seek(segment.fileOffset());
                in.readFully(out, copied, partLength);
            }
            copied += partLength;
        }
        return out;
    }

    /**
     * Reads back a piece that may already be on disk. Returns {@code null} if any of its files is
     * missing or too short. The caller must still check the bytes against the hash.
     */
    public byte[] readPieceIfPresent(int pieceIndex) throws IOException {
        try {
            return readRange(layout.pieceOffset(pieceIndex), layout.pieceLength(pieceIndex));
        } catch (IOException missing) {
            return null;
        }
    }

    /**
     * The pieces on disk that match their hash. Missing, short, or wrong pieces are left out, so
     * they get downloaded again.
     */
    public BitSet verifiedPieces() throws IOException {
        BitSet verified = new BitSet(layout.pieceCount());
        for (int i = 0; i < layout.pieceCount(); i++) {
            byte[] piece = readPieceIfPresent(i);
            if (piece != null && Sha1Hash.of(piece).equals(layout.info().pieces().get(i))) {
                verified.set(i);
            }
        }
        return verified;
    }

    /**
     * Makes every file exactly its declared length. This creates zero-length files, which a piece
     * never covers, and it trims any extra bytes a previous, longer file left behind. Call it
     * once the whole download is complete.
     */
    public void finishFiles() throws IOException {
        for (int i = 0; i < layout.info().files().size(); i++) {
            Path file = fileOnDisk(i);
            Files.createDirectories(file.getParent());
            try (RandomAccessFile out = new RandomAccessFile(file.toFile(), "rw")) {
                out.setLength(layout.file(i).length());
            }
        }
    }

    /**
     * Deletes the torrent's files from the output directory, then any directories that are left
     * empty, up to but not including the output directory itself. Files that are not there are
     * skipped. Other files in those directories are left alone.
     */
    public void deleteFiles() throws IOException {
        for (int i = 0; i < layout.info().files().size(); i++) {
            Path file = fileOnDisk(i);
            Files.deleteIfExists(file);
            for (Path dir = file.getParent(); dir != null && !dir.equals(root) && dir.startsWith(root); dir = dir.getParent()) {
                try {
                    Files.delete(dir);
                } catch (java.nio.file.DirectoryNotEmptyException stillUsed) {
                    break;
                } catch (java.nio.file.NoSuchFileException alreadyGone) {
                    // Another file of this torrent in the same directory removed it first.
                }
            }
        }
    }

    /**
     * Resolves where a file goes. The parser already rejects unsafe names, so this check is a
     * second line of defence: the result must stay inside the output directory.
     */
    private Path fileOnDisk(int fileIndex) throws IOException {
        Path target = root;
        for (String component : layout.file(fileIndex).path()) {
            target = target.resolve(PathRules.windowsSafe(component));
        }
        Path normalized = target.normalize();
        if (normalized.equals(root) || !normalized.startsWith(root)) {
            throw new IOException("refusing to write outside the output directory: " + normalized);
        }
        return normalized;
    }
}
