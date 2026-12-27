package com.vikasdubey.torrential.engine;

import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentFile;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;

/** Shared helpers for the manager tests: fixture torrents, their payloads, and polling for a state. */
final class ManagerFixtures {

    static final String SINGLE = "fixture-single.torrent";
    static final String MULTI = "fixture-multi.torrent";

    private ManagerFixtures() {}

    static Torrent load(String fileName) throws IOException {
        try (InputStream in = ManagerFixtures.class.getResourceAsStream("/torrents/" + fileName)) {
            return TorrentParser.parse(in.readAllBytes());
        }
    }

    /** The fixture with {@code announceUrl} as its tracker, as the bytes of a .torrent file. */
    static byte[] torrentFile(String fileName, String announceUrl) throws IOException {
        Torrent t = load(fileName);
        return EngineStore.encode(new Torrent(announceUrl, List.of(), t.creationDate(), t.comment(), t.createdBy(),
                t.infoHash(), t.info(), t.infoDictionary(), List.of()));
    }

    /** Byte i is (i * 7 + 3) mod 256, the data the fixtures were generated from. */
    static byte[] payload(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        return data;
    }

    /** Writes the torrent's complete content under {@code dir}, the way a finished download looks. */
    static void writeContent(Torrent torrent, Path dir) throws IOException {
        byte[] all = payload((int) torrent.info().totalLength());
        int offset = 0;
        for (TorrentFile file : torrent.info().files()) {
            Path target = dir;
            for (String part : file.path()) {
                target = target.resolve(part);
            }
            Files.createDirectories(target.getParent());
            Files.write(target, java.util.Arrays.copyOfRange(all, offset, offset + (int) file.length()));
            offset += (int) file.length();
        }
    }

    /** Polls until the torrent satisfies {@code condition}, and fails with its last status if it never does. */
    static TorrentStatus await(TorrentManager manager, String id, Predicate<TorrentStatus> condition) throws InterruptedException {
        long deadline = System.nanoTime() + 20_000_000_000L;
        TorrentStatus last = null;
        while (System.nanoTime() < deadline) {
            last = manager.status(id).orElse(null);
            if (last != null && condition.test(last)) {
                return last;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("condition not met in 20 s; last status: " + last);
    }

    static TorrentStatus awaitState(TorrentManager manager, String id, TorrentState state) throws InterruptedException {
        return await(manager, id, s -> s.state() == state);
    }

    /** Opens a manager with a short choking round, so a peer is unchoked in a fraction of a second. */
    static TorrentManager open(Path dataDir, Path downloads) throws IOException {
        return TorrentManager.open(dataDir, testSettings(downloads), java.time.Duration.ofMillis(100));
    }

    /** Settings for a test: loopback-friendly, no DHT, any free port. */
    static EngineSettings testSettings(Path downloads) {
        return EngineSettings.defaults(downloads).withListenPort(0).withEnableDht(false);
    }
}
