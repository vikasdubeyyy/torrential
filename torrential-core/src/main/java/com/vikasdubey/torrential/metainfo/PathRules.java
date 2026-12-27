package com.vikasdubey.torrential.metainfo;

import java.util.Locale;
import java.util.Set;

/**
 * Rules for the names a torrent asks us to create on disk. Torrent files are untrusted, so the
 * parser refuses any name that could escape the download folder: separators, {@code .} and
 * {@code ..}, control characters, and names too long for a filesystem.
 *
 * <p>Names that are safe on Linux but not on Windows (such as {@code CON}, {@code a:b}, or a name
 * ending in a dot) are accepted, and {@link #windowsSafe} rewrites them when they are written to disk.
 */
public final class PathRules {

    static final int MAX_COMPONENT_CHARS = 255;

    private static final Set<String> WINDOWS_DEVICE_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /** Characters Windows does not allow in a file name. */
    private static final String WINDOWS_INVALID = "<>:\"|?*";

    private PathRules() {}

    /**
     * Refuses a component that could leave the download folder, or that no filesystem can hold.
     *
     * @throws MetainfoException if the component is unsafe
     */
    public static void requireSafeComponent(String component) {
        if (component.isEmpty()) {
            throw reject("empty name");
        }
        if (component.equals(".") || component.equals("..")) {
            throw reject("'" + component + "' would refer to a directory outside the download");
        }
        if (component.length() > MAX_COMPONENT_CHARS) {
            throw reject("name is longer than " + MAX_COMPONENT_CHARS + " characters");
        }
        for (char c : component.toCharArray()) {
            if (c == '/' || c == '\\') {
                throw reject("'" + component + "' contains a path separator");
            }
            if (c < 0x20 || c == 0x7F) {
                throw reject("name contains a control character");
            }
        }
    }

    /**
     * The name to use on disk. Characters Windows forbids become {@code _}, a trailing dot or space
     * is replaced, and a reserved device name such as {@code CON} gets a leading {@code _}. Names
     * that are already valid come back unchanged, so Linux users see the names the torrent gave.
     */
    public static String windowsSafe(String component) {
        StringBuilder out = new StringBuilder(component.length());
        for (char c : component.toCharArray()) {
            out.append(WINDOWS_INVALID.indexOf(c) >= 0 ? '_' : c);
        }
        int end = out.length();
        if (end > 0 && (out.charAt(end - 1) == '.' || out.charAt(end - 1) == ' ')) {
            out.setCharAt(end - 1, '_');
        }
        String name = out.toString();
        String stem = name.split("\\.", 2)[0].toUpperCase(Locale.ROOT);
        if (WINDOWS_DEVICE_NAMES.contains(stem)) {
            name = "_" + name;
        }
        return name;
    }

    private static MetainfoException reject(String reason) {
        return new MetainfoException("unsafe torrent path: " + reason);
    }
}
