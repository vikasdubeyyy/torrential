package com.vikasdubey.torrential.engine;

import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.metainfo.Torrent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Plain files under the data directory:
 *
 * <pre>
 * settings.properties      engine settings
 * torrents/ID.properties   one per torrent: save path, paused, limits, magnet link, added time
 * torrents/ID.torrent      the torrent file, once its metadata is known
 * </pre>
 *
 * <p>Every file is written to a temporary name and then moved into place, so a crash leaves either
 * the old file or the new one. A file that cannot be read is skipped, so one bad entry does not
 * lose the rest of the list.
 */
final class EngineStore {

    /** What is saved for one torrent. {@code torrentFile} is null while a magnet link is unresolved. */
    record Saved(String id, Properties meta, byte[] torrentFile) { }

    private final Path settingsFile;
    private final Path torrentsDir;

    EngineStore(Path dataDir) throws IOException {
        this.settingsFile = dataDir.resolve("settings.properties");
        this.torrentsDir = Files.createDirectories(dataDir.resolve("torrents"));
    }

    boolean hasSettings() {
        return Files.isRegularFile(settingsFile);
    }

    EngineSettings loadSettings(EngineSettings fallback) {
        Properties p = readProperties(settingsFile);
        if (p == null) {
            return fallback;
        }
        try {
            return new EngineSettings(
                    Path.of(p.getProperty("defaultSavePath", fallback.defaultSavePath().toString())),
                    intOf(p, "listenPort", fallback.listenPort()),
                    intOf(p, "maxConnectionsPerTorrent", fallback.maxConnectionsPerTorrent()),
                    intOf(p, "maxActiveDownloads", fallback.maxActiveDownloads()),
                    Boolean.parseBoolean(p.getProperty("seedAfterDownload", String.valueOf(fallback.seedAfterDownload()))),
                    Boolean.parseBoolean(p.getProperty("enableDht", String.valueOf(fallback.enableDht()))),
                    new Bandwidth(longOf(p, "maxDownloadBytesPerSecond", 0), longOf(p, "maxUploadBytesPerSecond", 0)));
        } catch (RuntimeException unusable) {
            return fallback;
        }
    }

    void saveSettings(EngineSettings s) throws IOException {
        Properties p = new Properties();
        p.setProperty("defaultSavePath", s.defaultSavePath().toString());
        p.setProperty("listenPort", String.valueOf(s.listenPort()));
        p.setProperty("maxConnectionsPerTorrent", String.valueOf(s.maxConnectionsPerTorrent()));
        p.setProperty("maxActiveDownloads", String.valueOf(s.maxActiveDownloads()));
        p.setProperty("seedAfterDownload", String.valueOf(s.seedAfterDownload()));
        p.setProperty("enableDht", String.valueOf(s.enableDht()));
        p.setProperty("maxDownloadBytesPerSecond", String.valueOf(s.globalLimits().downloadBytesPerSecond()));
        p.setProperty("maxUploadBytesPerSecond", String.valueOf(s.globalLimits().uploadBytesPerSecond()));
        writeProperties(settingsFile, p, "Torrential engine settings");
    }

    void saveMeta(String id, Properties meta) throws IOException {
        writeProperties(torrentsDir.resolve(id + ".properties"), meta, "Torrential torrent " + id);
    }

    void saveTorrentFile(String id, byte[] bytes) throws IOException {
        writeAtomically(torrentsDir.resolve(id + ".torrent"), bytes);
    }

    void delete(String id) throws IOException {
        Files.deleteIfExists(torrentsDir.resolve(id + ".properties"));
        Files.deleteIfExists(torrentsDir.resolve(id + ".torrent"));
    }

    /** Every saved torrent whose properties file can be read, in the order they were added. */
    List<Saved> loadAll() throws IOException {
        List<Saved> saved = new ArrayList<>();
        try (Stream<Path> files = Files.list(torrentsDir)) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.getFileName().toString().endsWith(".properties"))::iterator) {
                String name = file.getFileName().toString();
                String id = name.substring(0, name.length() - ".properties".length());
                Properties meta = readProperties(file);
                if (meta == null) {
                    continue;
                }
                byte[] torrentFile = null;
                Path torrent = torrentsDir.resolve(id + ".torrent");
                if (Files.isRegularFile(torrent)) {
                    try {
                        torrentFile = Files.readAllBytes(torrent);
                    } catch (IOException unreadable) {
                        continue;
                    }
                }
                saved.add(new Saved(id, meta, torrentFile));
            }
        }
        saved.sort((a, b) -> Long.compare(longOf(a.meta(), "addedAt", 0), longOf(b.meta(), "addedAt", 0)));
        return saved;
    }

    /**
     * A {@code .torrent} file for a torrent that was built from a magnet link, so it can be loaded
     * again after a restart without asking peers for the metadata a second time. The info
     * dictionary is copied byte for byte, so the info hash is unchanged.
     */
    static byte[] encode(Torrent torrent) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('d');
        if (torrent.announce() != null) {
            writeKey(out, "announce");
            out.writeBytes(Bencode.encode(string(torrent.announce())));
        }
        if (!torrent.announceList().isEmpty()) {
            writeKey(out, "announce-list");
            List<BValue> tiers = new ArrayList<>();
            for (List<String> tier : torrent.announceList()) {
                tiers.add(new BList(tier.stream().map(EngineStore::string).map(BValue.class::cast).toList()));
            }
            out.writeBytes(Bencode.encode(new BList(tiers)));
        }
        writeKey(out, "info");
        out.writeBytes(torrent.infoDictionary());
        out.write('e');
        return out.toByteArray();
    }

    private static BString string(String text) {
        return new BString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeKey(ByteArrayOutputStream out, String key) {
        out.writeBytes(Bencode.encode(string(key)));
    }

    private static Properties readProperties(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (InputStream in = Files.newInputStream(file)) {
            Properties p = new Properties();
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            return p;
        } catch (IOException | IllegalArgumentException unreadable) {
            return null;
        }
    }

    private static void writeProperties(Path file, Properties p, String comment) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        p.store(new java.io.OutputStreamWriter(buffer, StandardCharsets.UTF_8), comment);
        writeAtomically(file, buffer.toByteArray());
    }

    private static void writeAtomically(Path file, byte[] bytes) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream out = Files.newOutputStream(temp)) {
            out.write(bytes);
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static int intOf(Properties p, String key, int fallback) {
        try {
            return Integer.parseInt(p.getProperty(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static long longOf(Properties p, String key, long fallback) {
        try {
            return Long.parseLong(p.getProperty(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
