package com.vikasdubey.torrential.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineStoreTest {

    @TempDir
    Path tmp;

    @Test
    void settingsRoundTrip() throws Exception {
        EngineStore store = new EngineStore(tmp);
        EngineSettings settings = new EngineSettings(tmp.resolve("dl"), 7000, 3, 2, false, false, new Bandwidth(5, 6));

        store.saveSettings(settings);

        assertEquals(settings, store.loadSettings(EngineSettings.defaults(tmp)));
    }

    @Test
    void missingOrBrokenSettingsFallBackToTheDefaults() throws Exception {
        EngineStore store = new EngineStore(tmp);
        EngineSettings fallback = EngineSettings.defaults(tmp.resolve("dl"));
        assertFalse(store.hasSettings());
        assertEquals(fallback, store.loadSettings(fallback));

        Files.writeString(tmp.resolve("settings.properties"), "listenPort=99999\n");
        assertEquals(fallback, store.loadSettings(fallback));
    }

    @Test
    void aSavedTorrentComesBackWithItsMetaAndFile() throws Exception {
        EngineStore store = new EngineStore(tmp);
        Properties meta = new Properties();
        meta.setProperty("addedAt", "5");
        meta.setProperty("savePath", "C:\\Users\\name with spaces\\=odd");
        store.saveMeta("aa", meta);
        store.saveTorrentFile("aa", new byte[] {1, 2, 3});
        store.saveMeta("bb", withAddedAt(2));

        List<EngineStore.Saved> loaded = store.loadAll();

        assertEquals(List.of("bb", "aa"), loaded.stream().map(EngineStore.Saved::id).toList(), "oldest first");
        EngineStore.Saved aa = loaded.get(1);
        assertEquals("C:\\Users\\name with spaces\\=odd", aa.meta().getProperty("savePath"));
        assertArrayEquals(new byte[] {1, 2, 3}, aa.torrentFile());
        assertNull(loaded.get(0).torrentFile());
        try (var files = Files.list(tmp.resolve("torrents"))) {
            assertTrue(files.noneMatch(f -> f.toString().endsWith(".tmp")), "no temporary file is left behind");
        }
    }

    @Test
    void deleteRemovesBothFiles() throws Exception {
        EngineStore store = new EngineStore(tmp);
        store.saveMeta("aa", withAddedAt(1));
        store.saveTorrentFile("aa", new byte[] {1});

        store.delete("aa");

        assertTrue(store.loadAll().isEmpty());
        store.delete("aa");
    }

    @Test
    void encodingATorrentKeepsTheInfoHashTrackersAndName() throws Exception {
        Torrent original = ManagerFixtures.load("fixture-multi.torrent");
        Torrent withTrackers = new Torrent("http://one.example/announce",
                List.of(List.of("http://one.example/announce"), List.of("udp://two.example:80", "http://three.example/a")),
                original.creationDate(), original.comment(), original.createdBy(), original.infoHash(),
                original.info(), original.infoDictionary(), List.of());

        Torrent again = TorrentParser.parse(EngineStore.encode(withTrackers));

        assertEquals(original.infoHash(), again.infoHash());
        assertEquals(withTrackers.announce(), again.announce());
        assertEquals(withTrackers.announceList(), again.announceList());
        assertEquals(original.info().name(), again.info().name());
        assertEquals(original.info().files(), again.info().files());
    }

    @Test
    void aTorrentWithoutATrackerEncodesToo() throws Exception {
        Torrent original = ManagerFixtures.load("fixture-single.torrent");
        Torrent bare = new Torrent(null, List.of(), null, null, null, original.infoHash(), original.info(),
                original.infoDictionary(), List.of());

        Torrent again = TorrentParser.parse(EngineStore.encode(bare));

        assertEquals(original.infoHash(), again.infoHash());
        assertNull(again.announce());
    }

    private static Properties withAddedAt(long millis) {
        Properties p = new Properties();
        p.setProperty("addedAt", String.valueOf(millis));
        return p;
    }
}
