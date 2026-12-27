package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.gui.config.ConfigStore;
import com.vikasdubey.torrential.gui.service.FakeTorrentService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsPresenterTest {
    @TempDir
    Path temp;

    private FakeTorrentService service;
    private Optional<Path> remembered = Optional.empty();
    private SettingsPresenter presenter;
    private Path active;

    @BeforeEach
    void setUp() {
        service = new FakeTorrentService();
        active = temp.resolve("data");
        presenter = new SettingsPresenter(service, new ConfigStore() {
            @Override
            public Optional<Path> dataDir() {
                return remembered;
            }

            @Override
            public void setDataDir(Path dir) {
                remembered = Optional.of(dir);
            }
        }, active);
    }

    @Test
    void showsCurrentFolders() {
        assertEquals(service.downloadDirectory().toString(), presenter.downloadDirText());
        assertEquals(active.toString(), presenter.dataDirText());
    }

    @Test
    void downloadFolderAppliesAtOnceWithoutRestart() {
        Path dl = temp.resolve("dl");
        SettingsPresenter.Outcome o = presenter.apply(dl.toString(), active.toString());
        assertTrue(o.ok());
        assertFalse(o.restartNeeded());
        assertEquals(dl, service.downloadDirectory());
        assertTrue(remembered.isEmpty());
    }

    @Test
    void newDataFolderIsRememberedAndNeedsARestart() {
        Path data2 = temp.resolve("data2");
        SettingsPresenter.Outcome o = presenter.apply(service.downloadDirectory().toString(), data2.toString());
        assertTrue(o.ok());
        assertTrue(o.restartNeeded());
        assertEquals(Optional.of(data2), remembered);
        assertEquals(data2.toString(), presenter.dataDirText());
    }

    @Test
    void rejectsBlankAndFilePaths() throws Exception {
        assertEquals("Download folder must not be empty", presenter.apply(" ", active.toString()).error());
        Path file = Files.writeString(temp.resolve("f.txt"), "x");
        assertEquals("Data folder is a file, not a folder", presenter.apply(temp.toString(), file.toString()).error());
        assertTrue(remembered.isEmpty());
    }
}
