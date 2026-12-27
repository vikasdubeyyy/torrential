package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.service.FileStatus;
import com.vikasdubey.torrential.gui.service.GeneralInfo;
import com.vikasdubey.torrential.gui.service.TorrentDetails;
import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Formatted rows for the four tabs of the details pane. {@code files} is the flat list with one row per file;
 * {@code fileTree} is the same files as folders and files, for the Files tab.
 */
public record DetailsRows(List<FileRow> files, List<PeerRow> peers, List<TrackerRow> trackers,
                          List<InfoRow> general, List<FileNode> fileTree) {
    public static final DetailsRows EMPTY = new DetailsRows(List.of(), List.of(), List.of(), List.of(), List.of());

    private static final DateTimeFormatter ADDED = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);

    public record FileRow(String path, String size, double progress, String progressText) { }

    public record PeerRow(String address, String client, String progress, String downSpeed, String upSpeed) { }

    public record TrackerRow(String url, String status, String seeds, String peers) { }

    /**
     * A folder or file in the Files tab. A folder's size, progress and remaining bytes add up its contents, so the
     * top level shows how far each part of the torrent has come.
     */
    public record FileNode(String name, String size, double progress, String progressText, String remaining,
                           boolean folder, List<FileNode> children) { }

    /** One line of the General tab. Lines with the same group are shown together. */
    public record InfoRow(String group, String label, String value) { }

    /** Longest path shown before the start is replaced by an ellipsis. */
    static final int MAX_PATH_CHARS = 80;

    public static DetailsRows of(TorrentDetails d) {
        return of(d, null);
    }

    /** @param status the selected torrent's table status, for the General tab's speeds, swarm and size; may be null */
    public static DetailsRows of(TorrentDetails d, TorrentStatus status) {
        String root = commonRoot(d.files().stream().map(f -> f.path()).toList());
        return new DetailsRows(
                d.files().stream().map(f -> new FileRow(
                        ellipsizeStart(relativePath(f.path(), root), MAX_PATH_CHARS), Formatters.bytes(f.size()),
                        f.progress(), Formatters.percent(f.progress()))).toList(),
                d.peers().stream().map(p -> new PeerRow(p.address(), p.client(), Formatters.percent(p.progress()),
                        Formatters.rate(p.downRate()), Formatters.rate(p.upRate()))).toList(),
                d.trackers().stream().map(t -> new TrackerRow(t.url(), t.status(), count(t.seeds()),
                        count(t.peers()))).toList(),
                general(d.general(), status),
                fileTree(d.files()));
    }

    /**
     * Folders first, then files, each by name. The torrent's own folder is dropped when every file sits in it,
     * as {@link #relativePath} does for the flat list.
     */
    static List<FileNode> fileTree(List<FileStatus> files) {
        String root = commonRoot(files.stream().map(FileStatus::path).toList());
        TreeBuilder top = new TreeBuilder("", false);
        for (FileStatus f : files) {
            String[] parts = relativePath(f.path(), root).split("/");
            TreeBuilder at = top;
            for (int i = 0; i < parts.length - 1; i++) {
                if (!parts[i].isEmpty()) {
                    at = at.kids.computeIfAbsent(parts[i], n -> new TreeBuilder(n, false));
                }
            }
            String leaf = parts[parts.length - 1];
            TreeBuilder file = new TreeBuilder(leaf, true);
            file.size = f.size();
            file.done = f.size() * f.progress();
            at.kids.put(leaf, file);
        }
        top.roll();
        return top.toNodes();
    }

    /** Accumulates a folder's totals from the files under it. */
    private static final class TreeBuilder {
        final String name;
        final boolean file;
        final Map<String, TreeBuilder> kids = new LinkedHashMap<>();
        long size;
        double done;

        TreeBuilder(String name, boolean file) {
            this.name = name;
            this.file = file;
        }

        void roll() {
            for (TreeBuilder k : kids.values()) {
                k.roll();
                size += k.size;
                done += k.done;
            }
        }

        List<FileNode> toNodes() {
            return kids.values().stream()
                    .sorted(Comparator.comparing((TreeBuilder k) -> k.file)
                            .thenComparing(k -> k.name, String.CASE_INSENSITIVE_ORDER))
                    .map(k -> {
                        double progress = k.size == 0 ? 1.0 : Math.min(1.0, k.done / k.size);
                        return new FileNode(k.name, Formatters.bytes(k.size), progress, Formatters.percent(progress),
                                Formatters.bytes(Math.max(0, Math.round(k.size - k.done))), !k.file, k.toNodes());
                    }).toList();
        }
    }

    /** The General tab's lines, in the order they are shown. Each part is skipped when its source is null. */
    static List<InfoRow> general(GeneralInfo g, TorrentStatus s) {
        List<InfoRow> rows = new ArrayList<>();
        if (g != null) {
            rows.add(new InfoRow("Transfer", "Downloaded", Formatters.bytes(g.downloaded())));
            rows.add(new InfoRow("Transfer", "Uploaded", Formatters.bytes(g.uploaded())));
            rows.add(new InfoRow("Transfer", "Share ratio", ratio(g.downloaded(), g.uploaded())));
        }
        if (s != null) {
            rows.add(new InfoRow("Transfer", "Download speed", Formatters.rate(s.downRate())));
            rows.add(new InfoRow("Transfer", "Upload speed", Formatters.rate(s.upRate())));
            rows.add(new InfoRow("Transfer", "ETA", s.state() == TorrentState.DOWNLOADING && s.progress() < 1
                    ? Formatters.eta(s.etaSeconds()) : "-"));
            rows.add(new InfoRow("Swarm", "State", s.state().label()));
            rows.add(new InfoRow("Swarm", "Connected peers", Integer.toString(s.peers())));
            rows.add(new InfoRow("Swarm", "Seeds among them", Integer.toString(s.seeds())));
            rows.add(new InfoRow("Information", "Size", Formatters.bytes(s.totalBytes())));
            rows.add(new InfoRow("Information", "Progress", Formatters.percent(s.progress())));
        }
        if (g != null) {
            rows.add(new InfoRow("Information", "Save in", g.savePath()));
            rows.add(new InfoRow("Information", "Added", g.addedAt() == null ? "-"
                    : ADDED.format(g.addedAt().atZone(ZoneId.systemDefault()))));
            rows.add(new InfoRow("Information", "Info hash", g.id()));
        }
        return List.copyOf(rows);
    }

    /** Uploaded divided by downloaded, or a dash before anything has been downloaded. */
    static String ratio(long downloaded, long uploaded) {
        return downloaded <= 0 ? "-" : String.format(Locale.ROOT, "%.2f", (double) uploaded / downloaded);
    }

    /**
     * The leading folder every path shares (the torrent folder), or "" when the files do not all sit in one
     * folder. A single file has no folder to strip.
     */
    static String commonRoot(List<String> paths) {
        if (paths.size() < 2) {
            return "";
        }
        int slash = paths.get(0).indexOf('/');
        if (slash <= 0) {
            return "";
        }
        String prefix = paths.get(0).substring(0, slash + 1);
        return paths.stream().allMatch(p -> p.startsWith(prefix)) ? prefix : "";
    }

    /** The path with the torrent folder removed. */
    static String relativePath(String path, String root) {
        return !root.isEmpty() && path.startsWith(root) && path.length() > root.length()
                ? path.substring(root.length()) : path;
    }

    /** Keeps the end of a long path, where the file name is, and marks the cut at the start. */
    static String ellipsizeStart(String text, int max) {
        return text.length() <= max ? text : "…" + text.substring(text.length() - (max - 1));
    }

    private static String count(int n) {
        return n < 0 ? "-" : Integer.toString(n);
    }
}
