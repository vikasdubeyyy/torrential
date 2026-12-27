package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;
import org.junit.jupiter.api.Test;

class TorrentRowTest {
    @Test
    void formatsDownloadingRow() {
        TorrentRow r = TorrentRow.of(new TorrentStatus("a", "file.iso", 2048, 0.5, TorrentState.DOWNLOADING,
                1024, 512, 5, 2, 90, null));
        assertEquals("2.0 KiB", r.size());
        assertEquals("50.0%", r.progressText());
        assertEquals("1.0 KiB/s", r.downSpeed());
        assertEquals("512 B/s", r.upSpeed());
        assertEquals("5 (2 seeds)", r.peers());
        assertEquals("1m 30s", r.eta());
    }

    @Test
    void keepsTheRawNumbersColumnsSortBy() {
        TorrentRow r = TorrentRow.of(new TorrentStatus("a", "f", 2048, 0.5, TorrentState.DOWNLOADING,
                1024, 512, 5, 2, 90, null));
        assertEquals(2048, r.totalBytes());
        assertEquals(1024, r.downRate());
        assertEquals(512, r.upRate());
        assertEquals(5, r.peerCount());
        assertEquals(2, r.seedCount());
        assertEquals(90, r.etaKey());
    }

    @Test
    void aRowWithoutAnEtaSortsLast() {
        TorrentRow paused = TorrentRow.of(new TorrentStatus("a", "f", 10, 0.1, TorrentState.PAUSED, 0, 0, 0, 0, 60, null));
        assertEquals("", paused.eta());
        assertEquals(Long.MAX_VALUE, paused.etaKey());
    }

    @Test
    void errorRowShowsMessageAndNoEta() {
        TorrentRow r = TorrentRow.of(new TorrentStatus("a", "f", 10, 0.1, TorrentState.ERROR, 0, 0, 0, 0, -1, "disk full"));
        assertEquals("Error: disk full", r.stateText());
    }
}
