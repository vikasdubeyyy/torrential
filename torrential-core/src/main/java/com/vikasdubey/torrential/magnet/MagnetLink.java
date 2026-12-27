package com.vikasdubey.torrential.magnet;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Locale;

/**
 * A magnet link (BEP 9): the info-hash of a torrent, plus optional hints about where to find it.
 *
 * @param infoHash the torrent's info-hash, from the {@code xt=urn:btih:} parameter
 * @param displayName the suggested name, from {@code dn}, or {@code null}
 * @param trackers tracker URLs from {@code tr}, in the order given
 * @param peers peers from {@code x.pe}, which are address:port literals
 * @param exactSources addresses of the {@code .torrent} file itself, from {@code xs}. Only HTTP and HTTPS ones are kept.
 * @param webSeeds HTTP servers that hold the files, from {@code ws} (BEP 19)
 */
public record MagnetLink(Sha1Hash infoHash, String displayName, List<String> trackers,
        List<InetSocketAddress> peers, List<String> exactSources, List<String> webSeeds) {

    public MagnetLink {
        trackers = List.copyOf(trackers);
        peers = List.copyOf(peers);
        exactSources = List.copyOf(exactSources);
        webSeeds = List.copyOf(webSeeds);
    }

    /** A link with no exact sources and no web seeds. */
    public MagnetLink(Sha1Hash infoHash, String displayName, List<String> trackers, List<InetSocketAddress> peers) {
        this(infoHash, displayName, trackers, peers, List.of(), List.of());
    }

    /**
     * Parses a magnet link. The info-hash may be 40 hex digits or 32 base32 characters, as the spec allows.
     *
     * @throws IllegalArgumentException if the link is not a magnet link, or has no usable info-hash
     */
    public static MagnetLink parse(String text) {
        if (!text.regionMatches(true, 0, "magnet:?", 0, "magnet:?".length())) {
            throw new IllegalArgumentException("not a magnet link");
        }
        Sha1Hash infoHash = null;
        String displayName = null;
        List<String> trackers = new ArrayList<>();
        List<InetSocketAddress> peers = new ArrayList<>();
        List<String> exactSources = new ArrayList<>();
        List<String> webSeeds = new ArrayList<>();

        for (String pair : text.substring("magnet:?".length()).split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = pair.substring(0, eq);
            String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            switch (key) {
                case "xt" -> {
                    if (infoHash == null && value.toLowerCase(Locale.ROOT).startsWith("urn:btih:")) {
                        infoHash = parseInfoHash(value.substring("urn:btih:".length()));
                    }
                }
                case "dn" -> displayName = value;
                case "tr" -> trackers.add(value);
                case "x.pe" -> parsePeer(value).ifPresent(peers::add);
                case "xs" -> {
                    if (isWebAddress(value)) {
                        exactSources.add(value);
                    }
                }
                case "ws" -> {
                    if (isWebAddress(value)) {
                        webSeeds.add(value);
                    }
                }
                default -> { }
            }
        }
        if (infoHash == null) {
            throw new IllegalArgumentException("magnet link has no xt=urn:btih: info-hash");
        }
        return new MagnetLink(infoHash, displayName, trackers, peers, exactSources, webSeeds);
    }

    /** Only http and https addresses are ever fetched. A link must not make the app read a local file or other scheme. */
    private static boolean isWebAddress(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static Sha1Hash parseInfoHash(String text) {
        byte[] bytes = switch (text.length()) {
            case 40 -> HexFormat.of().parseHex(text);
            case 32 -> base32(text);
            default -> throw new IllegalArgumentException("info-hash must be 40 hex or 32 base32 characters");
        };
        return new Sha1Hash(bytes);
    }

    /** RFC 4648 base32, without padding, as used by older magnet links. */
    static byte[] base32(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char c : text.toUpperCase(Locale.ROOT).toCharArray()) {
            int value;
            if (c >= 'A' && c <= 'Z') {
                value = c - 'A';
            } else if (c >= '2' && c <= '7') {
                value = c - '2' + 26;
            } else {
                throw new IllegalArgumentException("invalid base32 character: " + c);
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xFF);
                bits -= 8;
                buffer &= (1 << bits) - 1;
            }
        }
        return out.toByteArray();
    }

    /** Parses {@code host:port} or {@code [ipv6]:port}. Anything else is ignored. */
    private static Optional<InetSocketAddress> parsePeer(String text) {
        int colon = text.lastIndexOf(':');
        if (colon <= 0) {
            return Optional.empty();
        }
        String host = text.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        try {
            int port = Integer.parseInt(text.substring(colon + 1));
            if (port < 1 || port > 65535) {
                return Optional.empty();
            }
            return Optional.of(new InetSocketAddress(InetAddress.getByName(host), port));
        } catch (IllegalArgumentException | java.net.UnknownHostException malformed) {
            return Optional.empty();
        }
    }
}
