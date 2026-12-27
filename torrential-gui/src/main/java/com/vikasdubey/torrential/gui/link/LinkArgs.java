package com.vikasdubey.torrential.gui.link;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a browser or the file manager hands the app: a magnet link, or the path of a {@code .torrent} file, as plain
 * command-line words. Also the one-word-per-line form used to pass them to a copy of the app that is already running.
 */
public final class LinkArgs {
    private static final String MAGNET = "magnet:?";
    private static final String FILE = "file:";
    /** The line sent when there is nothing to add, only a request to bring the running window forward. */
    public static final String FOCUS = "focus";

    private LinkArgs() {
    }

    /** Magnet links and torrent files found in a launch; either list may be empty. */
    public record Links(List<Path> files, List<String> magnets) {
        public Links {
            files = List.copyOf(files);
            magnets = List.copyOf(magnets);
        }

        public boolean isEmpty() {
            return files.isEmpty() && magnets.isEmpty();
        }
    }

    /** Picks the magnet links and existing {@code .torrent} files out of the words; options and anything else are skipped. */
    public static Links parse(List<String> words) {
        List<Path> files = new ArrayList<>();
        List<String> magnets = new ArrayList<>();
        for (String raw : words) {
            String word = raw == null ? "" : raw.trim();
            if (word.toLowerCase(Locale.ROOT).startsWith(MAGNET)) {
                magnets.add(word);
            } else if (!word.startsWith("--") && word.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
                try {
                    Path path = Path.of(word).toAbsolutePath();
                    if (Files.isRegularFile(path)) {
                        files.add(path);
                    }
                } catch (java.nio.file.InvalidPathException e) {
                    // Not a path after all; ignore it like any other unknown word.
                }
            }
        }
        return new Links(files, magnets);
    }

    /** One line per item, or the focus line when there is nothing to add. */
    public static List<String> toLines(Links links) {
        if (links.isEmpty()) {
            return List.of(FOCUS);
        }
        List<String> lines = new ArrayList<>(links.magnets());
        for (Path file : links.files()) {
            lines.add(FILE + file);
        }
        return lines;
    }

    /** The inverse of {@link #toLines}; lines it does not understand are dropped. */
    public static Links fromLines(List<String> lines) {
        List<Path> files = new ArrayList<>();
        List<String> magnets = new ArrayList<>();
        for (String line : lines) {
            if (line.toLowerCase(Locale.ROOT).startsWith(MAGNET)) {
                magnets.add(line);
            } else if (line.startsWith(FILE)) {
                try {
                    files.add(Path.of(line.substring(FILE.length())));
                } catch (java.nio.file.InvalidPathException e) {
                    // Dropped, as documented.
                }
            }
        }
        return new Links(files, magnets);
    }
}
