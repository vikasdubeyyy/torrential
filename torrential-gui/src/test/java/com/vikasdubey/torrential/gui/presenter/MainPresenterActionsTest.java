package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.gui.config.AppPrefs;
import com.vikasdubey.torrential.gui.service.FakeTorrentService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Double-click, copy and drop actions of the main window's presenter. */
class MainPresenterActionsTest {
    private static final String HASH = "0123456789abcdef0123456789abcdef01234567";
    private static final String OTHER_HASH = "fedcba9876543210fedcba9876543210fedcba98";

    @TempDir
    Path tmp;

    private FakeTorrentService service;
    private MainPresenter presenter;
    private final List<String> errors = new ArrayList<>();
    private ViewState state;

    @BeforeEach
    void setUp() {
        service = FakeTorrentService.withDemoData();
        presenter = new MainPresenter(service, errors::add);
        presenter.start(s -> state = s);
    }

    private String stateOf(String id) {
        return state.rows().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow().stateText();
    }

    private Path torrentFile(String name) throws IOException {
        return Files.write(tmp.resolve(name), new byte[] {1});
    }

    @Test
    void doubleClickingADownloadingTorrentPausesItAndAgainResumesIt() {
        assertEquals(Optional.empty(), presenter.activate("demo-1"));
        assertEquals("Paused", stateOf("demo-1"));
        assertEquals(Optional.empty(), presenter.activate("demo-1"));
        assertEquals("Downloading", stateOf("demo-1"));
    }

    @Test
    void doubleClickingAFinishedTorrentGivesItsFolderAndLeavesItRunning() {
        assertEquals(Optional.of(service.downloadDirectory()), presenter.activate("demo-3"));
        assertEquals("Seeding", stateOf("demo-3"));
    }

    @Test
    void theChosenDoubleClickActionIsHonoured() {
        assertEquals(Optional.of(service.downloadDirectory()),
                presenter.activate("demo-1", AppPrefs.DoubleClick.OPEN_FOLDER));
        assertEquals("Downloading", stateOf("demo-1"));
        assertEquals(Optional.empty(), presenter.activate("demo-1", AppPrefs.DoubleClick.NOTHING));
        assertEquals("Downloading", stateOf("demo-1"));
    }

    @Test
    void doubleClickingATorrentThatIsGoneDoesNothing() {
        assertEquals(Optional.empty(), presenter.activate("nope"));
        assertTrue(errors.isEmpty());
    }

    @Test
    void magnetLinkNeedsAnInfoHashAsId() {
        assertEquals(Optional.empty(), presenter.magnetLink("demo-1"));
        presenter.addMagnet("magnet:?xt=urn:btih:" + HASH + "&dn=My%20File");
        assertEquals(Optional.of("magnet:?xt=urn:btih:" + HASH + "&dn=My+File"), presenter.magnetLink(HASH));
    }

    @Test
    void droppedTorrentFilesAndMagnetsAreAddedAndOtherFilesIgnored() throws IOException {
        int tried = presenter.addDropped(List.of(torrentFile("one.torrent"), torrentFile("notes.txt")),
                "magnet:?xt=urn:btih:" + HASH + "\nmagnet:?xt=urn:btih:" + OTHER_HASH);
        assertEquals(3, tried);
        assertEquals(7, state.rows().size());
        assertTrue(errors.isEmpty());
    }

    @Test
    void droppingNothingUsableSaysWhatCanBeDropped() throws IOException {
        assertEquals(0, presenter.addDropped(List.of(torrentFile("notes.txt")), "hello"));
        assertEquals(List.of("Drop .torrent files or magnet links to add them"), errors);
        assertEquals(4, state.rows().size());
    }

    @Test
    void aBadDroppedMagnetIsReportedButTheRestStillAdd() throws IOException {
        presenter.addDropped(List.of(), "magnet:?nothing magnet:?xt=urn:btih:" + HASH);
        assertEquals(5, state.rows().size());
        assertEquals(1, errors.size());
    }

    @Test
    void aDragIsAcceptedOnlyWhenSomethingInItCanBeAdded() throws IOException {
        assertTrue(MainPresenter.acceptsDrop(List.of(Path.of("a.TORRENT")), null));
        assertTrue(MainPresenter.acceptsDrop(List.of(), "see MAGNET:?xt=urn:btih:abc"));
        assertFalse(MainPresenter.acceptsDrop(List.of(Path.of("a.zip")), "plain text"));
        assertFalse(MainPresenter.acceptsDrop(List.of(), null));
    }

    @Test
    void saveFolderIsKnownForEveryDemoTorrent() {
        assertEquals(Optional.of(service.downloadDirectory()), presenter.saveFolder("demo-2"));
        assertEquals(Optional.empty(), presenter.saveFolder("nope"));
    }
}
