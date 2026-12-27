package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vikasdubey.torrential.gui.service.FileStatus;
import com.vikasdubey.torrential.gui.service.GeneralInfo;
import com.vikasdubey.torrential.gui.service.TorrentDetails;
import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class DetailsRowsTest {
    private static List<String> paths(TorrentDetails d) {
        return DetailsRows.of(d).files().stream().map(DetailsRows.FileRow::path).toList();
    }

    private static TorrentDetails files(String... paths) {
        return new TorrentDetails(java.util.Arrays.stream(paths).map(p -> new FileStatus(p, 10, 0.5)).toList(),
                List.of(), List.of());
    }

    @Test
    void torrentFolderIsStrippedWhenAllFilesShareIt() {
        assertEquals(List.of("a.dat", "sub/b.dat"), paths(files("Movie/a.dat", "Movie/sub/b.dat")));
    }

    @Test
    void pathsKeepTheirFolderWhenNotShared() {
        assertEquals(List.of("A/a.dat", "B/b.dat"), paths(files("A/a.dat", "B/b.dat")));
        assertEquals(List.of("only/one.dat"), paths(files("only/one.dat")));
    }

    @Test
    void longPathKeepsItsEndWithEllipsisAtTheStart() {
        String s = "x".repeat(100) + "/file.iso";
        String shown = DetailsRows.ellipsizeStart(s, 20);
        assertEquals(20, shown.length());
        assertEquals('\u2026', shown.charAt(0));
        assertEquals(true, shown.endsWith("/file.iso"));
        assertEquals("short.txt", DetailsRows.ellipsizeStart("short.txt", 20));
    }

    @Test
    void rowsApplyTheLimit() {
        String deep = "d/".repeat(60) + "name.bin";
        String shown = paths(files("R/" + deep, "R/other")).get(0);
        assertEquals(DetailsRows.MAX_PATH_CHARS, shown.length());
        assertEquals(true, shown.endsWith("name.bin"));
    }

    private static List<FileStatus> status(Object... pathSizeProgress) {
        List<FileStatus> list = new java.util.ArrayList<>();
        for (int i = 0; i < pathSizeProgress.length; i += 3) {
            list.add(new FileStatus((String) pathSizeProgress[i], ((Number) pathSizeProgress[i + 1]).longValue(),
                    ((Number) pathSizeProgress[i + 2]).doubleValue()));
        }
        return list;
    }

    @Test
    void treeDropsTheTorrentFolderAndNestsTheRest() {
        List<DetailsRows.FileNode> tree = DetailsRows.fileTree(status(
                "Movie/readme.txt", 100, 1.0, "Movie/video/a.mkv", 1000, 0.5, "Movie/video/b.mkv", 1000, 0.0));
        assertEquals(List.of("video", "readme.txt"), tree.stream().map(DetailsRows.FileNode::name).toList());
        DetailsRows.FileNode video = tree.get(0);
        assertEquals(true, video.folder());
        assertEquals(List.of("a.mkv", "b.mkv"), video.children().stream().map(DetailsRows.FileNode::name).toList());
    }

    @Test
    void aFolderAddsUpItsFilesSizeProgressAndRemaining() {
        DetailsRows.FileNode video = DetailsRows.fileTree(status(
                "Movie/video/a.mkv", 1024, 0.5, "Movie/video/b.mkv", 1024, 0.0, "Movie/x", 1, 1.0)).get(0);
        assertEquals("2.0 KiB", video.size());
        assertEquals("25.0%", video.progressText());
        assertEquals("1.5 KiB", video.remaining());
    }

    @Test
    void aSingleFileTorrentIsOneLeafAndNoFolder() {
        List<DetailsRows.FileNode> tree = DetailsRows.fileTree(status("disc.iso", 2048, 1.0));
        assertEquals(1, tree.size());
        assertEquals(false, tree.get(0).folder());
        assertEquals("0 B", tree.get(0).remaining());
    }

    @Test
    void foldersListBeforeFilesAndNamesSortIgnoringCase() {
        List<DetailsRows.FileNode> tree = DetailsRows.fileTree(status(
                "R/b.txt", 1, 1.0, "R/A.txt", 1, 1.0, "R/sub/z", 1, 1.0));
        assertEquals(List.of("sub", "A.txt", "b.txt"), tree.stream().map(DetailsRows.FileNode::name).toList());
    }

    @Test
    void anEmptyFileCountsAsDone() {
        assertEquals(1.0, DetailsRows.fileTree(status("empty.txt", 0, 0.0)).get(0).progress());
    }

    @Test
    void generalTabListsTransferSwarmAndInformation() {
        GeneralInfo info = new GeneralInfo("abc123", "D:/Downloads", Instant.parse("2026-10-27T03:00:00Z"), 1024, 512);
        TorrentStatus status = new TorrentStatus("abc123", "n", 4096, 0.25, TorrentState.DOWNLOADING,
                2048, 0, 3, 1, 90, null);
        List<DetailsRows.InfoRow> rows = DetailsRows.general(info, status);
        Function<String, String> value = label -> rows.stream()
                .filter(r -> r.label().equals(label)).findFirst().orElseThrow().value();
        assertEquals("0.50", value.apply("Share ratio"));
        assertEquals("2.0 KiB/s", value.apply("Download speed"));
        assertEquals("1m 30s", value.apply("ETA"));
        assertEquals("3", value.apply("Connected peers"));
        assertEquals("4.0 KiB", value.apply("Size"));
        assertEquals("abc123", value.apply("Info hash"));
        assertEquals(List.of("Transfer", "Swarm", "Information"),
                rows.stream().map(DetailsRows.InfoRow::group).distinct().toList());
    }

    @Test
    void ratioIsADashUntilSomethingIsDownloaded() {
        assertEquals("-", DetailsRows.ratio(0, 100));
        assertEquals("1.50", DetailsRows.ratio(100, 150));
    }

    @Test
    void generalIsEmptyWhenThereIsNothingToShow() {
        assertEquals(List.of(), DetailsRows.general(null, null));
    }
}
