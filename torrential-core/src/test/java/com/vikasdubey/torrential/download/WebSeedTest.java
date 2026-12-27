package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vikasdubey.torrential.metainfo.FileLayout;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentFile;
import com.vikasdubey.torrential.metainfo.TorrentInfo;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.peer.PeerLedger;
import com.vikasdubey.torrential.peer.RateLimiter;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Serves a two-file torrent over HTTP with range support, and downloads it from there. */
class WebSeedTest {

    private static final int PIECE_LENGTH = 16;
    private static final PeerId OUR_ID = new PeerId("-TR0001-000000000777".getBytes(StandardCharsets.US_ASCII));

    @TempDir
    Path tmp;

    /** The served files, by their path under the web seed URL. */
    private final Map<String, byte[]> served = new HashMap<>();
    /** How many of the next requests the server refuses with a 503. */
    private final AtomicInteger refusals = new AtomicInteger();
    private final AtomicInteger requests = new AtomicInteger();
    private byte[] whole;
    private TorrentInfo info;
    private HttpServer server;
    private String base;

    @BeforeEach
    void setUp() throws IOException {
        byte[] a = new byte[10];
        byte[] b = new byte[25];
        for (int i = 0; i < a.length; i++) {
            a[i] = (byte) (i * 3);
        }
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (i * 7 + 1);
        }
        served.put("root/a.bin", a);
        served.put("root/dir/b.bin", b);
        whole = new byte[a.length + b.length];
        System.arraycopy(a, 0, whole, 0, a.length);
        System.arraycopy(b, 0, whole, a.length, b.length);

        List<Sha1Hash> pieces = new ArrayList<>();
        for (int start = 0; start < whole.length; start += PIECE_LENGTH) {
            pieces.add(Sha1Hash.of(Arrays.copyOfRange(whole, start, Math.min(whole.length, start + PIECE_LENGTH))));
        }
        info = new TorrentInfo("root", PIECE_LENGTH, pieces, List.of(
                new TorrentFile(List.of("root", "a.bin"), a.length),
                new TorrentFile(List.of("root", "dir", "b.bin"), b.length)));

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::serve);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /** Answers a range request for one served file, or 404 for anything else. */
    private void serve(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        if (refusals.getAndDecrement() > 0) {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
            return;
        }
        byte[] content = served.get(exchange.getRequestURI().getPath().substring(1));
        String range = exchange.getRequestHeaders().getFirst("Range");
        if (content == null || range == null) {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        String[] bounds = range.substring("bytes=".length()).split("-");
        byte[] body = Arrays.copyOfRange(content, Integer.parseInt(bounds[0]), Integer.parseInt(bounds[1]) + 1);
        exchange.sendResponseHeaders(206, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private byte[] expectedPiece(int pieceIndex) {
        int start = pieceIndex * PIECE_LENGTH;
        return Arrays.copyOfRange(whole, start, Math.min(whole.length, start + PIECE_LENGTH));
    }

    @Test
    void fetchesEachPieceEvenWhenItSpansTwoFiles() throws IOException {
        WebSeed seed = new WebSeed(base, FileLayout.of(info), HttpClient.newHttpClient());

        // Piece 0 covers the whole first file and the start of the second.
        for (int piece = 0; piece < info.pieces().size(); piece++) {
            assertArrayEquals(expectedPiece(piece), seed.fetchPiece(piece));
        }
    }

    @Test
    void aMultiFileBaseUrlMustEndInASlash() {
        FileLayout layout = FileLayout.of(info);
        assertThrows(IllegalArgumentException.class,
                () -> new WebSeed("http://127.0.0.1:1/root", layout, HttpClient.newHttpClient()));
    }

    @Test
    void bytesThatFailTheHashCheckAreRejected() throws IOException {
        WebSeed seed = new WebSeed(base, FileLayout.of(info), HttpClient.newHttpClient());
        served.put("root/a.bin", new byte[10]);

        assertThrows(IOException.class, () -> seed.fetchPiece(0));
    }

    private Torrent torrentWith(List<String> webSeeds) {
        return new Torrent(null, List.of(), null, null, null,
                Sha1Hash.of("web seed test".getBytes(StandardCharsets.US_ASCII)), info, new byte[0], webSeeds);
    }

    @Test
    void downloadsEverythingFromAWebSeedWithoutAnyPeer() throws Exception {
        new TorrentDownloader(torrentWith(List.of(base)), tmp, OUR_ID, DownloadListener.NONE)
                .download(List.of(), 1);

        assertArrayEquals(served.get("root/a.bin"), Files.readAllBytes(tmp.resolve("root/a.bin")));
        assertArrayEquals(served.get("root/dir/b.bin"), Files.readAllBytes(tmp.resolve("root/dir/b.bin")));
    }

    @Test
    void webSeedBytesAreCountedAndSlowedByTheDownloadLimit() throws Exception {
        RateLimiter limit = new RateLimiter(10);
        long start = System.nanoTime();

        new TorrentDownloader(torrentWith(List.of(base)), tmp, OUR_ID, DownloadListener.NONE, new PeerLedger(), limit)
                .download(List.of(), 1);

        // 35 bytes at 10 B/s with one second of burst leaves about 2.5 s of waiting.
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() >= 2000);
        assertEquals(whole.length, limit.totalBytes());
        assertArrayEquals(served.get("root/dir/b.bin"), Files.readAllBytes(tmp.resolve("root/dir/b.bin")));
    }

    @Test
    void aWebSeedThatThrowsGivesItsPieceBackSoAnotherSeedFinishesTheDownload() {
        // A valid URL that the HTTP client refuses to send to, so fetching throws instead of failing with an IOException.
        String broken = "http://127.0.0.1:99999/";

        assertTimeoutPreemptively(Duration.ofSeconds(30), () ->
                new TorrentDownloader(torrentWith(List.of(broken, base)), tmp, OUR_ID, DownloadListener.NONE)
                        .download(List.of(), 1));

        assertArrayEquals(served.get("root/a.bin"), assertDoesNotThrow(() -> Files.readAllBytes(tmp.resolve("root/a.bin"))));
        assertArrayEquals(served.get("root/dir/b.bin"),
                assertDoesNotThrow(() -> Files.readAllBytes(tmp.resolve("root/dir/b.bin"))));
    }

    @Test
    void aWebSeedStopsWaitingWhenThePiecesLeftBelongToNobody() {
        TorrentDownloader downloader = new TorrentDownloader(torrentWith(List.of(base)), tmp, OUR_ID,
                DownloadListener.NONE);
        PiecePicker picker = new PiecePicker(info.pieces().size(), new BitSet());
        // A worker claimed piece 0 and then died without giving it back.
        picker.claim(piece -> piece == 0);
        WebSeed seed = new WebSeed(base, FileLayout.of(info), HttpClient.newHttpClient());

        assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> downloader.workWebSeed(seed, picker, new AtomicInteger(1)));

        // It fetched the other pieces, then ended instead of sleeping forever on piece 0.
        assertEquals(info.pieces().size() - 1, picker.doneCount());
        assertFalse(picker.allDone());
    }

    @Test
    void theBackoffDoublesAfterEachFailureAndStopsAtItsCap() {
        Duration one = Duration.ofSeconds(1);

        assertEquals(Duration.ofSeconds(1), TorrentDownloader.backoffAfter(one, 1));
        assertEquals(Duration.ofSeconds(2), TorrentDownloader.backoffAfter(one, 2));
        assertEquals(Duration.ofSeconds(8), TorrentDownloader.backoffAfter(one, 4));
        assertEquals(TorrentDownloader.WEB_SEED_MAX_BACKOFF, TorrentDownloader.backoffAfter(one, 5));
        assertEquals(TorrentDownloader.WEB_SEED_MAX_BACKOFF, TorrentDownloader.backoffAfter(one, 50));
        assertEquals(TorrentDownloader.WEB_SEED_MAX_BACKOFF,
                TorrentDownloader.backoffAfter(Duration.ofMinutes(5), 1));
    }

    @Test
    void aWebSeedThatFailsForAWhileIsTriedAgainAndFinishesTheDownload() {
        refusals.set(3);
        TorrentDownloader downloader = new TorrentDownloader(torrentWith(List.of(base)), tmp, OUR_ID,
                DownloadListener.NONE);
        downloader.setWebSeedBackoff(Duration.ofMillis(5));

        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> downloader.download(List.of(), 1));

        assertArrayEquals(served.get("root/a.bin"), assertDoesNotThrow(() -> Files.readAllBytes(tmp.resolve("root/a.bin"))));
        assertArrayEquals(served.get("root/dir/b.bin"),
                assertDoesNotThrow(() -> Files.readAllBytes(tmp.resolve("root/dir/b.bin"))));
    }

    @Test
    void aWebSeedThatNeverRecoversIsGivenUpOnAfterTheFailureLimit() {
        refusals.set(Integer.MAX_VALUE);
        TorrentDownloader downloader = new TorrentDownloader(torrentWith(List.of(base)), tmp, OUR_ID,
                DownloadListener.NONE);
        downloader.setWebSeedBackoff(Duration.ofMillis(1));

        IOException failure = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> assertThrows(IOException.class, () -> downloader.download(List.of(), 1)));

        assertTrue(failure.getMessage().startsWith("download incomplete"), failure.getMessage());
        assertEquals(TorrentDownloader.WEB_SEED_FAILURE_LIMIT, requests.get());
    }
    @Test
    void anExcludedPeerIsNeverContactedAndIsNotRememberedAsKnown() throws Exception {
        try (ServerSocket self = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            self.setSoTimeout(500);
            InetSocketAddress ours = new InetSocketAddress(InetAddress.getLoopbackAddress(), self.getLocalPort());
            TorrentDownloader downloader = new TorrentDownloader(torrentWith(List.of(base)), tmp, OUR_ID,
                    DownloadListener.NONE);
            downloader.excludePeers(ours::equals);

            downloader.download(List.of(ours), 1);

            assertThrows(java.net.SocketTimeoutException.class, self::accept);
            assertFalse(downloader.knownPeers().contains(ours));
        }
    }
    @Test
    void aWebSeedUrlWithoutASchemeOrHostIsRejectedWhenItIsCreated() {
        FileLayout layout = FileLayout.of(info);

        for (String bad : List.of("/2/items/", "ftp://example.com/files/", "http:///files/", "not a url/", "")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new WebSeed(bad, layout, HttpClient.newHttpClient()), bad);
        }
    }

    @Test
    void aTorrentWithOnlyAnUnusableWebSeedFailsCleanlyInsteadOfRetrying() {
        TorrentDownloader downloader = new TorrentDownloader(torrentWith(List.of("/2/items/")), tmp, OUR_ID,
                DownloadListener.NONE);

        IOException failure = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertThrows(IOException.class, () -> downloader.download(List.of(), 1)));

        assertTrue(failure.getMessage().startsWith("download incomplete"), failure.getMessage());
        assertEquals(0, requests.get());
    }
}
