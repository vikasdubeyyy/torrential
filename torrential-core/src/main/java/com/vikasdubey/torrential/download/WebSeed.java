package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Fetches pieces from an HTTP server that holds the torrent's files (BEP 19, web seeding). A piece
 * is requested as a byte range of each file it covers, so no peer is involved. The bytes are
 * checked against the piece's hash before they are returned.
 *
 * <p>For a multi-file torrent the URL must end with {@code /}, and each file lives under it at its
 * path. A single-file torrent may use a URL that names the file itself.
 */
final class WebSeed {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private final String url;
    private final FileLayout layout;
    private final HttpClient http;
    private final boolean singleFile;

    /**
     * @throws IllegalArgumentException if the URL cannot name the torrent's files
     */
    WebSeed(String url, FileLayout layout, HttpClient http) {
        requireHttpUrl(url);
        this.url = url;
        this.layout = layout;
        this.http = http;
        this.singleFile = layout.info().files().size() == 1 && layout.file(0).path().size() == 1;
        if (!url.endsWith("/") && !singleFile) {
            throw new IllegalArgumentException("a multi-file torrent needs a web seed URL ending in '/'");
        }
    }

    /** A web seed must be an absolute http or https URL with a host. Anything else can never be fetched. */
    private static void requireHttpUrl(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("not a valid URL: " + url, e);
        }
        String scheme = uri.getScheme();
        boolean http = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        if (!http || uri.getHost() == null) {
            throw new IllegalArgumentException("a web seed needs an absolute http or https URL: " + url);
        }
    }

    String url() {
        return url;
    }

    /**
     * Downloads one piece from the web seed.
     *
     * @throws IOException if the server fails, answers without the requested range, or sends bytes
     *         that do not match the piece's hash
     */
    byte[] fetchPiece(int pieceIndex) throws IOException {
        byte[] piece = new byte[layout.pieceLength(pieceIndex)];
        int copied = 0;
        for (FileLayout.Segment segment : layout.pieceSegments(pieceIndex)) {
            int length = Math.toIntExact(segment.length());
            byte[] part = fetchRange(segment.fileIndex(), segment.fileOffset(), length);
            System.arraycopy(part, 0, piece, copied, length);
            copied += length;
        }
        if (!Sha1Hash.of(piece).equals(layout.info().pieces().get(pieceIndex))) {
            throw new IOException("web seed sent data that fails the hash check for piece " + pieceIndex);
        }
        return piece;
    }

    private byte[] fetchRange(int fileIndex, long offset, int length) throws IOException {
        URI uri = fileUri(fileIndex);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Range", "bytes=" + offset + "-" + (offset + length - 1))
                .GET()
                .build();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while fetching from a web seed");
        }
        if (response.statusCode() != 206 || response.body().length != length) {
            throw new IOException("web seed answered " + response.statusCode() + " with "
                    + response.body().length + " bytes for " + uri);
        }
        return response.body();
    }

    /** The URL of one file: the base URL with the file's path under it, each component encoded. */
    URI fileUri(int fileIndex) {
        if (singleFile && !url.endsWith("/")) {
            return URI.create(url);
        }
        List<String> path = layout.file(fileIndex).path();
        StringBuilder uri = new StringBuilder(url);
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) {
                uri.append('/');
            }
            uri.append(URLEncoder.encode(path.get(i), StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return URI.create(uri.toString());
    }
}
