package com.vikasdubey.torrential.metainfo;

import static com.vikasdubey.torrential.metainfo.Fixtures.DEBIAN_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TorrentParserTest {

    @Test
    void parsesDebianSingleFileTorrent() {
        Torrent torrent = TorrentParser.parse(Fixtures.torrent(DEBIAN_NAME + ".torrent"));

        // Hash cross-checked against an independent SHA-1 over the raw info bytes.
        assertEquals("7acf8fb590b2060dd9c3146ef770169d593433b0", torrent.infoHash().hex());
        assertEquals("http://bttracker.debian.org:6969/announce", torrent.announce());

        TorrentInfo info = torrent.info();
        assertEquals(DEBIAN_NAME, info.name());
        assertEquals(262144, info.pieceLength());
        assertEquals(3024, info.pieceCount());
        assertEquals(792723456L, info.totalLength());
        assertEquals(List.of(new TorrentFile(List.of(DEBIAN_NAME), 792723456L)), info.files());
    }

    @Test
    void parsesMultiFileTorrentWithNestedPathsAndEmptyFile() {
        Torrent torrent = TorrentParser.parse(Fixtures.torrent("fixture-multi.torrent"));

        assertEquals("85e70bebd3a9f30036861b1b6107ffa8460f4f62", torrent.infoHash().hex());
        assertEquals("http://tracker.example.test/announce", torrent.announce());
        assertEquals(Instant.ofEpochSecond(1700000000L), torrent.creationDate());
        assertEquals("Torrential fixture generator", torrent.createdBy());
        assertNull(torrent.comment());

        TorrentInfo info = torrent.info();
        assertEquals("fixture-multi", info.name());
        assertEquals(16, info.pieceLength());
        assertEquals(3, info.pieceCount());
        assertEquals(40L, info.totalLength());
        assertEquals(List.of(
                new TorrentFile(List.of("fixture-multi", "readme.txt"), 10),
                new TorrentFile(List.of("fixture-multi", "dir", "data.bin"), 25),
                new TorrentFile(List.of("fixture-multi", "dir", "empty.txt"), 0),
                new TorrentFile(List.of("fixture-multi", "dir", "sub", "last.txt"), 5)), info.files());
    }

    @Test
    void torrentWithoutAnnounceIsAccepted() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        Torrent torrent = TorrentParser.parse(Bencode.encode(new BDict(Map.of("info", new BDict(info)))));

        assertNull(torrent.announce());
        assertEquals(List.of(), torrent.announceList());
    }

    @Test
    void readsAnnounceListTiers() {
        Map<String, BValue> root = new HashMap<>();
        root.put("announce-list", new BList(List.of(
                new BList(List.of(str("http://a.test/announce"), str("http://b.test/announce"))),
                new BList(List.of(str("http://c.test/announce"))))));
        root.put("info", new BDict(singleFileInfo("file.bin", 10, 16, 1)));

        Torrent torrent = TorrentParser.parse(Bencode.encode(new BDict(root)));

        assertEquals(List.of(
                List.of("http://a.test/announce", "http://b.test/announce"),
                List.of("http://c.test/announce")), torrent.announceList());
    }

    @Test
    void infoHashCoversOriginalBytesNotAReencoding() {
        // Keys deliberately out of canonical order. Re-encoding would sort them and change the bytes.
        byte[] info = concat(
                ascii("d4:name8:file.bin6:lengthi10e12:piece lengthi16e6:pieces20:"),
                new byte[20],
                ascii("e"));
        byte[] torrent = concat(ascii("d4:info"), info, ascii("e"));

        Torrent parsed = TorrentParser.parse(torrent);

        assertEquals(Sha1Hash.of(info), parsed.infoHash());
        assertNotEquals(Sha1Hash.of(Bencode.encode(Bencode.decode(info))), parsed.infoHash());
    }

    @Test
    void rejectsMissingInfo() {
        byte[] data = Bencode.encode(new BDict(Map.of("announce", str("http://a.test/announce"))));
        assertThrows(MetainfoException.class, () -> TorrentParser.parse(data));
    }

    @Test
    void rejectsInfoThatIsNotADictionary() {
        byte[] data = ascii("d4:infoi1ee");
        assertThrows(MetainfoException.class, () -> TorrentParser.parse(data));
    }

    @Test
    void rejectsBothLengthAndFiles() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        info.put("files", new BList(List.of(fileEntry(10, "a.bin"))));
        assertRejected(info);
    }

    @Test
    void rejectsNeitherLengthNorFiles() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        info.remove("length");
        assertRejected(info);
    }

    @Test
    void rejectsPiecesThatAreNotMultipleOf20Bytes() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        info.put("pieces", new BString(new byte[21]));
        assertRejected(info);
    }

    @Test
    void rejectsPieceCountThatDoesNotMatchTotalLength() {
        // 100 bytes at 50 per piece needs 2 hashes, not 3.
        Map<String, BValue> info = singleFileInfo("file.bin", 100, 50, 3);
        assertRejected(info);
    }

    @Test
    void rejectsZeroPieceLength() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 0, 1);
        assertRejected(info);
    }

    @Test
    void rejectsPieceLengthAboveIntRange() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 1L << 31, 1);
        assertRejected(info);
    }

    @Test
    void rejectsNegativeFileLength() {
        Map<String, BValue> info = singleFileInfo("file.bin", -1, 16, 1);
        assertRejected(info);
    }

    @Test
    void rejectsLengthOfWrongType() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        info.put("length", str("10"));
        assertRejected(info);
    }

    @Test
    void rejectsFilesWithNoEntries() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        info.remove("length");
        info.put("files", new BList(List.of()));
        assertRejected(info);
    }

    @Test
    void rejectsParentDirectoryTraversal() {
        assertRejected(multiFileInfo(List.of("..", "etc", "passwd")));
    }

    @Test
    void rejectsAbsolutePathComponent() {
        assertRejected(multiFileInfo(List.of("/etc", "passwd")));
    }

    @Test
    void acceptsWindowsDriveRelativeComponentAndKeepsItsRawName() throws Exception {
        // The name is only rewritten when it is written to disk, so the torrent parses as given.
        Torrent parsed = parseMultiFile(List.of("C:evil.txt"));
        assertEquals(List.of("root", "C:evil.txt"), parsed.info().files().get(0).path());
    }

    @Test
    void rejectsTwoNamesThatWouldBecomeTheSameFileOnWindows() {
        // "a:b" is written as "a_b", so these two would collide on disk.
        Map<String, BValue> info = multiFileInfoEntries(List.of(List.of("a:b"), List.of("a_b")));
        assertRejected(info);
    }

    @Test
    void acceptsWindowsReservedDeviceNameAndKeepsItsRawName() throws Exception {
        Torrent parsed = parseMultiFile(List.of("CON.txt"));
        assertEquals("CON.txt", parsed.info().files().get(0).path().get(1));
    }

    /** Parses a multi-file torrent whose only file is at the given path. */
    private static Torrent parseMultiFile(List<String> path) {
        Map<String, BValue> info = multiFileInfo(path);
        return TorrentParser.parse(Bencode.encode(new BDict(Map.of("info", new BDict(info)))));
    }

    @Test
    void rejectsInvalidUtf8Name() {
        Map<String, BValue> info = singleFileInfo("file.bin", 10, 16, 1);
        info.put("name", new BString(new byte[] {(byte) 0xC3, 0x28}));
        assertRejected(info);
    }

    @Test
    void rejectsFilesThatDifferOnlyByCase() {
        Map<String, BValue> info = multiFileInfoEntries(List.of(
                List.of("Readme.txt"), List.of("readme.TXT")));
        assertRejected(info);
    }

    @Test
    void rejectsFileThatIsAlsoADirectoryOfAnotherFile() {
        Map<String, BValue> info = multiFileInfoEntries(List.of(
                List.of("a"), List.of("a", "b")));
        assertRejected(info);
    }

    private static void assertRejected(Map<String, BValue> info) {
        byte[] data = Bencode.encode(new BDict(Map.of("info", new BDict(info))));
        assertThrows(MetainfoException.class, () -> TorrentParser.parse(data));
    }

    /** A multi-file torrent with one file at the given path, length 1, and a matching piece count. */
    private static Map<String, BValue> multiFileInfo(List<String> path) {
        return multiFileInfoEntries(List.of(path));
    }

    private static Map<String, BValue> multiFileInfoEntries(List<List<String>> paths) {
        List<BValue> files = new ArrayList<>();
        for (List<String> path : paths) {
            files.add(entry(1, path));
        }
        long total = paths.size();
        int pieceCount = (int) Math.ceilDiv(total, 16L);
        Map<String, BValue> info = new HashMap<>();
        info.put("name", str("root"));
        info.put("piece length", new BInteger(16));
        info.put("pieces", new BString(new byte[20 * pieceCount]));
        info.put("files", new BList(files));
        return info;
    }

    private static Map<String, BValue> singleFileInfo(String name, long length, long pieceLength, int pieceCount) {
        Map<String, BValue> info = new HashMap<>();
        info.put("name", str(name));
        info.put("piece length", new BInteger(pieceLength));
        info.put("pieces", new BString(new byte[20 * pieceCount]));
        info.put("length", new BInteger(length));
        return info;
    }

    private static BDict fileEntry(long length, String name) {
        return entry(length, List.of(name));
    }

    private static BDict entry(long length, List<String> path) {
        List<BValue> components = new ArrayList<>();
        for (String component : path) {
            components.add(str(component));
        }
        return new BDict(Map.of("length", new BInteger(length), "path", new BList(components)));
    }

    private static BString str(String text) {
        return new BString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }
}
