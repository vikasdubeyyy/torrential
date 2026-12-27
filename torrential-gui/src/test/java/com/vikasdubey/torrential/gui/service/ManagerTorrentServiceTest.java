package com.vikasdubey.torrential.gui.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.engine.EngineSettings;
import com.vikasdubey.torrential.engine.TorrentManager;
import com.vikasdubey.torrential.gui.presenter.MainPresenter;
import com.vikasdubey.torrential.gui.presenter.TorrentRow;
import com.vikasdubey.torrential.gui.presenter.ViewState;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the GUI's service port against the real engine in temp folders. No network: DHT is off, the torrent is
 * already complete on disk, so it goes straight to seeding.
 */
class ManagerTorrentServiceTest {
    private static final String NAME = "sample.bin";
    private static final String MAGNET = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Magnet%20Thing";

    @TempDir
    Path temp;

    private Path dataDir;
    private Path saveDir;
    private Path torrentFile;
    private ManagerTorrentService service;
    private final List<ManagerTorrentService> opened = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        dataDir = temp.resolve("data");
        saveDir = temp.resolve("downloads");
        Files.createDirectories(saveDir);
        byte[] content = new byte[5000];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i * 31);
        }
        Files.write(saveDir.resolve(NAME), content);
        torrentFile = temp.resolve("sample.torrent");
        Files.write(torrentFile, torrentBytes(content));
        service = open();
    }

    @AfterEach
    void tearDown() {
        opened.forEach(ManagerTorrentService::close);
    }

    private ManagerTorrentService open() throws IOException {
        EngineSettings defaults = EngineSettings.defaults(saveDir).withEnableDht(false).withListenPort(0);
        ManagerTorrentService s = new ManagerTorrentService(TorrentManager.open(dataDir, defaults));
        opened.add(s);
        return s;
    }

    private static byte[] torrentBytes(byte[] content) throws NoSuchAlgorithmException, IOException {
        byte[] hash = MessageDigest.getInstance("SHA-1").digest(content);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write("d8:announce27:http://127.0.0.1:9/announce4:infod6:lengthi".getBytes(StandardCharsets.US_ASCII));
        b.write((content.length + "e4:name" + NAME.length() + ":" + NAME + "12:piece lengthi16384e6:pieces20:")
                .getBytes(StandardCharsets.US_ASCII));
        b.write(hash);
        b.write("ee".getBytes(StandardCharsets.US_ASCII));
        return b.toByteArray();
    }

    private static Snapshot latest(TorrentService s) {
        AtomicReference<Snapshot> ref = new AtomicReference<>();
        s.subscribe(ref::set).close();
        return ref.get();
    }

    private static void await(String what, ManagerTorrentService s, Predicate<Snapshot> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.test(latest(s))) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("timed out waiting for " + what + "; last: " + latest(s));
    }

    /** Engine events arrive on the engine's thread, so a presenter's view lags the service a little. */
    private static void awaitView(String what, AtomicReference<ViewState> state, Predicate<ViewState> condition)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            ViewState v = state.get();
            if (v != null && condition.test(v)) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("timed out waiting for " + what + "; last: " + state.get());
    }

    private static Predicate<ViewState> rowIn(String id, TorrentState want) {
        return v -> v.rows().stream().anyMatch(r -> r.id().equals(id) && r.state() == want);
    }

    private static Predicate<Snapshot> hasState(String id, TorrentState state) {
        return snap -> snap.torrents().stream().anyMatch(t -> t.id().equals(id) && t.state() == state);
    }

    @Test
    void addedTorrentFileIsVerifiedAndSeeds() throws Exception {
        String id = service.addTorrentFile(torrentFile);
        await("seeding", service, hasState(id, TorrentState.SEEDING));
        TorrentStatus t = latest(service).torrents().get(0);
        assertEquals(NAME, t.name());
        assertEquals(5000, t.totalBytes());
        assertEquals(1.0, t.progress());
        TorrentDetails d = service.details(id).orElseThrow();
        assertEquals(1, d.files().size());
        assertEquals(1.0, d.files().get(0).progress());
        assertTrue(d.peers().isEmpty());
        assertTrue(service.details("nope").isEmpty());
    }

    @Test
    void pauseResumeAndRemoveThroughThePresenter() throws Exception {
        List<String> errors = new ArrayList<>();
        AtomicReference<ViewState> state = new AtomicReference<>();
        MainPresenter presenter = new MainPresenter(service, errors::add);
        presenter.start(state::set);

        String id = service.addTorrentFile(torrentFile);
        awaitView("seeding row", state, rowIn(id, TorrentState.SEEDING));
        presenter.select(Set.of(id));
        assertTrue(state.get().canPause());
        assertFalse(state.get().canResume());
        assertEquals(1, state.get().details().files().size());

        presenter.pauseSelected();
        awaitView("paused row", state, rowIn(id, TorrentState.PAUSED));
        assertTrue(state.get().canResume());
        TorrentRow row = state.get().rows().get(0);
        assertEquals("Paused", row.stateText());

        presenter.resumeSelected();
        awaitView("seeding again", state, rowIn(id, TorrentState.SEEDING));

        presenter.removeSelected(false);
        awaitView("empty list", state, v -> v.rows().isEmpty());
        assertFalse(state.get().canRemove());
        assertTrue(Files.exists(saveDir.resolve(NAME)), "keep-files removal must leave the data");
        assertTrue(errors.isEmpty(), errors.toString());
        presenter.close();
    }

    @Test
    void removeWithDeleteFilesDeletesTheData() throws Exception {
        String id = service.addTorrentFile(torrentFile);
        await("seeding", service, hasState(id, TorrentState.SEEDING));
        service.remove(id, true);
        assertFalse(Files.exists(saveDir.resolve(NAME)));
    }

    @Test
    void duplicatesAndBadInputBecomeServiceExceptions() throws Exception {
        service.addTorrentFile(torrentFile);
        TorrentServiceException dup = assertThrows(TorrentServiceException.class, () -> service.addTorrentFile(torrentFile));
        assertTrue(dup.getMessage().startsWith("Already in the list"), dup.getMessage());

        Path junk = Files.writeString(temp.resolve("junk.torrent"), "not bencode");
        assertThrows(TorrentServiceException.class, () -> service.addTorrentFile(junk));
        assertThrows(TorrentServiceException.class, () -> service.addTorrentFile(temp.resolve("missing.torrent")));
        assertThrows(TorrentServiceException.class, () -> service.addMagnet("http://example.com"));
        assertThrows(TorrentServiceException.class, () -> service.pause("unknown"));
    }

    @Test
    void magnetShowsUpWhileMetadataIsMissing() throws Exception {
        String id = service.addMagnet(MAGNET);
        assertEquals("0123456789abcdef0123456789abcdef01234567", id);
        TorrentStatus t = latest(service).torrents().get(0);
        assertEquals("Magnet Thing", t.name());
        // With DHT off and no trackers the engine may already have given up ("no peers"), which is also fine to show.
        assertTrue(t.state() == TorrentState.QUEUED || t.state() == TorrentState.METADATA
                || t.state() == TorrentState.ERROR && t.errorMessage() != null, t.toString());
        assertThrows(TorrentServiceException.class, () -> service.addMagnet(MAGNET));
        service.remove(id, false);
        assertTrue(latest(service).torrents().isEmpty());
    }

    @Test
    void limitsAndFolderApplyAndSurviveARestart() throws Exception {
        assertEquals(BandwidthLimits.UNLIMITED, service.limits());
        service.setLimits(new BandwidthLimits(300 * 1024, 50 * 1024));
        Path other = temp.resolve("elsewhere");
        service.setDownloadDirectory(other);
        assertTrue(Files.isDirectory(other));
        String id = service.addTorrentFile(torrentFile);
        service.close();

        ManagerTorrentService again = open();
        assertEquals(new BandwidthLimits(300 * 1024, 50 * 1024), again.limits());
        assertEquals(other, again.downloadDirectory());
        assertEquals(id, latest(again).torrents().get(0).id(), "the torrent list is persisted in the data folder");
    }

    @Test
    void engineOptionsAreSavedAndSurviveARestart() throws Exception {
        EngineOptions changed = new EngineOptions(7777, 33, 2, false, false);
        service.setOptions(changed);
        assertEquals(changed, service.options());
        service.close();

        ManagerTorrentService again = open();
        assertEquals(changed, again.options());
    }

    @Test
    void subscriptionDeliversChangesUntilClosed() throws Exception {
        List<Snapshot> seen = new ArrayList<>();
        TorrentService.Subscription sub = service.subscribe(snap -> {
            synchronized (seen) {
                seen.add(snap);
            }
        });
        service.addTorrentFile(torrentFile);
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            synchronized (seen) {
                if (seen.size() >= 2) {
                    break;
                }
            }
            Thread.sleep(50);
        }
        sub.close();
        synchronized (seen) {
            assertTrue(seen.size() >= 2, "initial snapshot plus the add");
        }
        assertTrue(seen.get(0).torrents().isEmpty());
    }
}
