package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

class StatusFilterTest {
    private static TorrentStatus torrent(TorrentState state, double progress, long down, long up) {
        return new TorrentStatus("id", "name", 1000, progress, state, down, up, 0, 0, -1, null);
    }

    private static List<StatusFilter> matching(TorrentStatus s) {
        return java.util.Arrays.stream(StatusFilter.values()).filter(f -> f.matches(s)).toList();
    }

    @Test
    void aDownloadingTorrentWithSpeedIsDownloadingRunningAndActive() {
        assertEquals(List.of(StatusFilter.ALL, StatusFilter.DOWNLOADING, StatusFilter.RUNNING, StatusFilter.ACTIVE),
                matching(torrent(TorrentState.DOWNLOADING, 0.4, 500, 0)));
    }

    @Test
    void aDownloadingTorrentWithNoSpeedIsStalledAndInactive() {
        List<StatusFilter> m = matching(torrent(TorrentState.DOWNLOADING, 0.4, 0, 0));
        assertTrue(m.contains(StatusFilter.STALLED));
        assertTrue(m.contains(StatusFilter.INACTIVE));
        assertFalse(m.contains(StatusFilter.ACTIVE));
    }

    @Test
    void aFinishedSeedIsSeedingAndCompleted() {
        List<StatusFilter> m = matching(torrent(TorrentState.SEEDING, 1.0, 0, 300));
        assertTrue(m.contains(StatusFilter.SEEDING));
        assertTrue(m.contains(StatusFilter.COMPLETED));
        assertFalse(m.contains(StatusFilter.STALLED));
    }

    @Test
    void aPausedFinishedTorrentIsCompletedButNotRunning() {
        List<StatusFilter> m = matching(torrent(TorrentState.PAUSED, 1.0, 0, 0));
        assertTrue(m.contains(StatusFilter.PAUSED));
        assertTrue(m.contains(StatusFilter.COMPLETED));
        assertFalse(m.contains(StatusFilter.RUNNING));
    }

    @Test
    void checkingAndErrorHaveTheirOwnRows() {
        assertTrue(StatusFilter.CHECKING.matches(torrent(TorrentState.CHECKING, 0.5, 0, 0)));
        assertTrue(StatusFilter.ERRORED.matches(torrent(TorrentState.ERROR, 0.1, 0, 0)));
        assertFalse(StatusFilter.RUNNING.matches(torrent(TorrentState.ERROR, 0.1, 0, 0)));
    }

    @Test
    void rowTextShowsTheCount() {
        assertEquals("Downloading (2)", new FilterCount(StatusFilter.DOWNLOADING, 2).text());
    }
}
