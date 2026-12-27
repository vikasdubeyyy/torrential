package com.vikasdubey.torrential.metainfo;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The {@code info} dictionary: what gets downloaded and how it is split into pieces.
 *
 * <p>The constructor enforces the invariants that the rest of the engine relies on,
 * so any instance is consistent however it was built.
 *
 * @param name the file name for a single-file torrent, or the root directory for a multi-file one
 * @param pieceLength bytes per piece; every piece except possibly the last has this length
 * @param pieces SHA-1 hash of each piece, in order
 * @param files every file, in the order they appear in the torrent's byte stream
 */
public record TorrentInfo(String name, int pieceLength, List<Sha1Hash> pieces, List<TorrentFile> files) {

    public TorrentInfo {
        PathRules.requireSafeComponent(name);
        if (pieceLength <= 0) {
            throw new MetainfoException("piece length must be positive: " + pieceLength);
        }
        pieces = List.copyOf(pieces);
        files = List.copyOf(files);
        if (files.isEmpty()) {
            throw new MetainfoException("torrent has no files");
        }
        requireNoPathConflicts(files);

        long total = sumLengths(files);
        long expectedPieces = Math.ceilDiv(total, (long) pieceLength);
        if (pieces.size() != expectedPieces) {
            throw new MetainfoException("expected " + expectedPieces + " piece hashes for "
                    + total + " bytes, found " + pieces.size());
        }
    }

    /** Total size of all files in bytes. */
    public long totalLength() {
        return sumLengths(files);
    }

    public int pieceCount() {
        return pieces.size();
    }

    private static long sumLengths(List<TorrentFile> files) {
        long total = 0;
        for (TorrentFile file : files) {
            try {
                total = Math.addExact(total, file.length());
            } catch (ArithmeticException e) {
                throw new MetainfoException("total size exceeds 64 bits");
            }
        }
        return total;
    }

    /**
     * Rejects two files with the same path, and a file that is also a directory of
     * another file. Paths are compared case-insensitively because Windows and macOS
     * default filesystems are case-insensitive.
     */
    private static void requireNoPathConflicts(List<TorrentFile> files) {
        Set<String> filePaths = new HashSet<>();
        Set<String> directories = new HashSet<>();
        for (TorrentFile file : files) {
            List<String> path = file.path();
            if (!filePaths.add(keyOf(path))) {
                throw new MetainfoException("two files share the path " + keyOf(path));
            }
            for (int i = 1; i < path.size(); i++) {
                directories.add(keyOf(path.subList(0, i)));
            }
        }
        for (String directory : directories) {
            if (filePaths.contains(directory)) {
                throw new MetainfoException("'" + directory + "' is both a file and a directory");
            }
        }
    }

    /** The key two paths are compared by: the names as they will be written, lowercased. */
    private static String keyOf(List<String> path) {
        return path.stream()
                .map(component -> PathRules.windowsSafe(component).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining("/"));
    }
}
