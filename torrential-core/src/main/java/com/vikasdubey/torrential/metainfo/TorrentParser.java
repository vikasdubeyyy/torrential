package com.vikasdubey.torrential.metainfo;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.ByteSpan;
import com.vikasdubey.torrential.bencode.SpannedValue;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Turns the bytes of a {@code .torrent} file into a {@link Torrent}.
 *
 * <p>Required fields and their types are enforced. Optional metadata is also type-checked,
 * but text is decoded leniently only where the spec allows it. Text fields must be valid UTF-8.
 */
public final class TorrentParser {

    private TorrentParser() {}

    public static Torrent parse(Path path) throws IOException {
        return parse(Files.readAllBytes(path));
    }

    public static Torrent parse(byte[] data) {
        SpannedValue spanned = Bencode.decodeWithSpans(data);
        BDict root = dictValue(spanned.value(), "torrent");

        BDict info = dictValue(requireField(root, "info"), "info");
        // The info-hash must cover the exact bytes on disk, not a re-encoding of the parsed dictionary.
        ByteSpan infoSpan = spanned.topLevelSpans().get("info");
        Sha1Hash infoHash = Sha1Hash.of(infoSpan.slice(data));

        return new Torrent(
                optionalText(root, "announce"),
                announceList(root),
                creationDate(root),
                optionalText(root, "comment"),
                optionalText(root, "created by"),
                infoHash,
                parseInfo(info),
                infoSpan.slice(data),
                webSeeds(root));
    }

    /** The {@code url-list} web seeds. The spec allows one URL as a string, or a list of them. */
    private static List<String> webSeeds(BDict root) {
        BValue value = field(root, "url-list");
        if (value == null) {
            return List.of();
        }
        if (value instanceof BString) {
            return List.of(text(value, "url-list"));
        }
        List<String> urls = new ArrayList<>();
        for (BValue url : listValue(value, "url-list").items()) {
            urls.add(text(url, "url-list URL"));
        }
        return urls;
    }

    private static TorrentInfo parseInfo(BDict info) {
        String name = text(requireField(info, "name"), "name");
        int pieceLength = pieceLength(info);
        List<Sha1Hash> pieces = pieces(info);

        BValue length = field(info, "length");
        BValue files = field(info, "files");
        if ((length == null) == (files == null)) {
            throw error("info must contain exactly one of 'length' or 'files'");
        }
        List<TorrentFile> torrentFiles = length != null
                ? List.of(new TorrentFile(List.of(name), integer(length, "length")))
                : parseFiles(name, listValue(files, "files"));

        return new TorrentInfo(name, pieceLength, pieces, torrentFiles);
    }

    private static int pieceLength(BDict info) {
        long value = integer(requireField(info, "piece length"), "piece length");
        if (value <= 0 || value > Integer.MAX_VALUE) {
            throw error("'piece length' must be between 1 and " + Integer.MAX_VALUE + ": " + value);
        }
        return (int) value;
    }

    private static List<Sha1Hash> pieces(BDict info) {
        byte[] raw = binary(requireField(info, "pieces"), "pieces");
        if (raw.length % Sha1Hash.LENGTH != 0) {
            throw error("'pieces' must be a multiple of 20 bytes, got " + raw.length);
        }
        List<Sha1Hash> hashes = new ArrayList<>(raw.length / Sha1Hash.LENGTH);
        for (int i = 0; i < raw.length; i += Sha1Hash.LENGTH) {
            hashes.add(new Sha1Hash(Arrays.copyOfRange(raw, i, i + Sha1Hash.LENGTH)));
        }
        return hashes;
    }

    /** Paths in a multi-file torrent sit under the torrent name, the same as a single file does. */
    private static List<TorrentFile> parseFiles(String rootName, BList entries) {
        List<TorrentFile> files = new ArrayList<>();
        for (BValue entry : entries.items()) {
            BDict file = dictValue(entry, "files entry");
            long length = integer(requireField(file, "length"), "length");
            BList path = listValue(requireField(file, "path"), "path");
            List<String> components = new ArrayList<>();
            components.add(rootName);
            for (BValue component : path.items()) {
                components.add(text(component, "path component"));
            }
            files.add(new TorrentFile(components, length));
        }
        return files;
    }

    private static List<List<String>> announceList(BDict root) {
        BValue tiers = field(root, "announce-list");
        if (tiers == null) {
            return List.of();
        }
        List<List<String>> result = new ArrayList<>();
        for (BValue tier : listValue(tiers, "announce-list").items()) {
            List<String> urls = new ArrayList<>();
            for (BValue url : listValue(tier, "announce-list tier").items()) {
                urls.add(text(url, "announce-list URL"));
            }
            result.add(urls);
        }
        return result;
    }

    private static Instant creationDate(BDict root) {
        BValue value = field(root, "creation date");
        return value == null ? null : Instant.ofEpochSecond(integer(value, "creation date"));
    }

    private static String optionalText(BDict root, String key) {
        BValue value = field(root, key);
        return value == null ? null : text(value, key);
    }

    /** Returns the value for {@code key}, or {@code null} if the dictionary does not have it. */
    private static BValue field(BDict dict, String key) {
        return dict.entries().get(key);
    }

    private static BValue requireField(BDict dict, String key) {
        BValue value = field(dict, key);
        if (value == null) {
            throw error("missing required field '" + key + "'");
        }
        return value;
    }

    private static BDict dictValue(BValue value, String what) {
        if (value instanceof BDict dict) {
            return dict;
        }
        throw error(what + " must be a dictionary");
    }

    private static BList listValue(BValue value, String what) {
        if (value instanceof BList list) {
            return list;
        }
        throw error(what + " must be a list");
    }

    private static long integer(BValue value, String what) {
        if (value instanceof BInteger integer) {
            return integer.value();
        }
        throw error(what + " must be an integer");
    }

    private static byte[] binary(BValue value, String what) {
        if (value instanceof BString string) {
            return string.bytes();
        }
        throw error(what + " must be a byte string");
    }

    /** Decodes a byte string as UTF-8 and rejects anything that is not valid UTF-8. */
    private static String text(BValue value, String what) {
        byte[] bytes = binary(value, what);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw error(what + " is not valid UTF-8");
        }
    }

    private static MetainfoException error(String message) {
        return new MetainfoException(message);
    }
}
