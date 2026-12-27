package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.gui.config.ConfigStore;
import com.vikasdubey.torrential.gui.service.EngineOptions;
import com.vikasdubey.torrential.gui.service.FakeTorrentService;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreferencesPresenterTest {
    @TempDir
    Path tmp;

    private FakeTorrentService service;
    private PreferencesPresenter presenter;
    private Path dataDir;

    @BeforeEach
    void setUp() {
        service = FakeTorrentService.withDemoData();
        dataDir = tmp.resolve("data");
        ConfigStore store = new ConfigStore() {
            private Path dir;

            @Override
            public Optional<Path> dataDir() {
                return Optional.ofNullable(dir);
            }

            @Override
            public void setDataDir(Path d) {
                dir = d;
            }
        };
        presenter = new PreferencesPresenter(service, new SettingsPresenter(service, store, dataDir));
    }

    private PreferencesPresenter.Entries entries(String port, String conns, String active, String down, String up,
                                                 boolean seed, boolean dht) {
        return new PreferencesPresenter.Entries(tmp.resolve("dl").toString(), dataDir.toString(), down, up, port, conns,
                active, seed, dht);
    }

    @Test
    void validEntriesAreSavedToTheService() {
        PreferencesPresenter.Outcome o = presenter.apply(entries("7000", "20", "5", "100", "50", false, true));
        assertTrue(o.ok());
        assertEquals(new EngineOptions(7000, 20, 5, false, true), service.options());
        assertEquals(100 * 1024, service.limits().maxDownBytesPerSecond());
        assertEquals(50 * 1024, service.limits().maxUpBytesPerSecond());
        assertEquals(tmp.resolve("dl"), service.downloadDirectory());
    }

    @Test
    void changingThePortOrDhtSaysARestartIsNeeded() {
        assertFalse(presenter.apply(entries("6881", "8", "3", "", "", true, true)).restartNeeded());
        assertTrue(presenter.apply(entries("7000", "8", "3", "", "", true, true)).restartNeeded());
        assertTrue(presenter.apply(entries("7000", "8", "3", "", "", true, false)).restartNeeded());
    }

    @Test
    void changingOnlyQueueOrConnectionsNeedsNoRestart() {
        assertFalse(presenter.apply(entries("6881", "50", "1", "", "", false, true)).restartNeeded());
    }

    @Test
    void badNumbersAreReportedByNameAndNothingIsSaved() {
        EngineOptions before = service.options();
        assertEquals("Port must be a whole number", presenter.apply(entries("abc", "8", "3", "", "", true, true)).error());
        assertEquals("Port must be between 0 and 65535", presenter.apply(entries("70000", "8", "3", "", "", true, true)).error());
        assertEquals("Connections per torrent must be between 1 and 10000",
                presenter.apply(entries("6881", "0", "3", "", "", true, true)).error());
        assertEquals("Downloads at the same time must be between 0 and 1000",
                presenter.apply(entries("6881", "8", "-1", "", "", true, true)).error());
        assertEquals("Download limit must be a whole number of KiB/s",
                presenter.apply(entries("6881", "8", "3", "x", "", true, true)).error());
        assertEquals(before, service.options());
    }

    @Test
    void aBadFolderStopsTheSaveBeforeTheOptionsChange() {
        EngineOptions before = service.options();
        PreferencesPresenter.Outcome o = presenter.apply(new PreferencesPresenter.Entries(" ", dataDir.toString(), "", "",
                "7000", "8", "3", true, true));
        assertFalse(o.ok());
        assertEquals(before, service.options());
    }

    @Test
    void optionsRejectOutOfRangeValues() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new EngineOptions(-1, 8, 3, true, true));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new EngineOptions(6881, 0, 3, true, true));
    }
}
