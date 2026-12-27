package com.vikasdubey.torrential.tracker;

import com.vikasdubey.torrential.bencode.BencodeException;
import com.vikasdubey.torrential.bencode.Bencode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Announces to an HTTP or HTTPS tracker (BEP 3). Requests always use the compact
 * format (BEP 23).
 *
 * <p>Parameters are appended to the tracker URL, and any query string already in it
 * is kept. Binary values such as the info-hash are percent-encoded byte by byte.
 */
public final class HttpTrackerClient implements TrackerClient {

    /** Upper bound on the reply body. A compact reply with 1000 peers is about 6 KB. */
    static final int MAX_RESPONSE_BYTES = 1 << 20;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final String USER_AGENT = "Torrential/0.1";

    private final URI announceUri;
    private final HttpClient http;

    public HttpTrackerClient(URI announceUri) {
        this(announceUri, defaultClient());
    }

    /**
     * @throws IllegalArgumentException if the URL is not http or https
     */
    public HttpTrackerClient(URI announceUri, HttpClient http) {
        String scheme = announceUri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("not an HTTP(S) tracker URL: " + announceUri);
        }
        this.announceUri = announceUri;
        this.http = http;
    }

    @Override
    public AnnounceResponse announce(AnnounceRequest request) throws IOException {
        HttpRequest httpRequest = HttpRequest.newBuilder(queryUri(request))
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();

        HttpResponse<InputStream> response = send(httpRequest);
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                throw new TrackerException("tracker returned HTTP " + response.statusCode());
            }
            byte[] bytes = readBounded(body);
            try {
                return AnnounceResponseParser.parse(Bencode.decode(bytes));
            } catch (BencodeException e) {
                throw new TrackerException("tracker reply is not valid bencode: " + e.getMessage());
            }
        }
    }

    private URI queryUri(AnnounceRequest request) {
        StringBuilder url = new StringBuilder(announceUri.toString());
        url.append(announceUri.getRawQuery() == null ? '?' : '&');
        url.append("info_hash=").append(PercentEncoding.encode(request.infoHash().bytes()))
                .append("&peer_id=").append(PercentEncoding.encode(request.peerId().bytes()))
                .append("&port=").append(request.port())
                .append("&uploaded=").append(request.uploaded())
                .append("&downloaded=").append(request.downloaded())
                .append("&left=").append(request.left())
                .append("&compact=1")
                .append("&numwant=").append(request.numWant());
        if (request.event() != AnnounceEvent.NONE) {
            url.append("&event=").append(request.event().wireName());
        }
        return URI.create(url.toString());
    }

    private HttpResponse<InputStream> send(HttpRequest request) throws IOException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("announce interrupted");
        }
    }

    private static byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (out.size() + n > MAX_RESPONSE_BYTES) {
                throw new TrackerException("tracker reply exceeds " + MAX_RESPONSE_BYTES + " bytes");
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                // Trackers speak HTTP/1.1. The JDK's default HTTP/2 offer adds an h2c Upgrade
                // header, which some trackers answer with 400 Bad Request.
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }
}
