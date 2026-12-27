package com.vikasdubey.torrential.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {

    private static final String FIXTURE_NAME = "fixture-single.bin";
    private static final String FIXTURE_HASH = "75b0039eb61cbff485ad71aa34f12ae8c10a33ea";

    @TempDir
    Path tmp;

    /** Runs the CLI and returns its exit status, with stdout and stderr captured. */
    private static final class Result {
        final int status;
        final String out;
        final String err;

        Result(int status, String out, String err) {
            this.status = status;
            this.out = out;
            this.err = err;
        }
    }

    /** A port nothing is listening on, so the test never collides with a torrent client that is running. */
    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Result run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = Main.run(args,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private Path fixture() throws IOException {
        Path torrent = tmp.resolve("fixture-single.torrent");
        try (InputStream in = getClass().getResourceAsStream("/torrents/fixture-single.torrent")) {
            Files.write(torrent, in.readAllBytes());
        }
        return torrent;
    }

    @Test
    void noArgumentsPrintsUsageAndFails() {
        Result result = run();
        assertEquals(2, result.status);
        assertTrue(result.out.contains("usage"), result.out);
    }

    @Test
    void helpSucceeds() {
        assertEquals(0, run("help").status);
    }

    @Test
    void unknownCommandFails() {
        Result result = run("frobnicate");
        assertEquals(2, result.status);
        assertTrue(result.err.contains("unknown command"), result.err);
    }

    @Test
    void inspectShowsWhatTheTorrentContains() throws IOException {
        Result result = run("inspect", fixture().toString());

        assertEquals(0, result.status, result.err);
        assertTrue(result.out.contains(FIXTURE_NAME), result.out);
        assertTrue(result.out.contains(FIXTURE_HASH), result.out);
        assertTrue(result.out.contains("50000 bytes"), result.out);
        assertTrue(result.out.contains("4 of 16384 bytes"), result.out);
    }

    @Test
    void inspectReportsAMissingFile() {
        Result result = run("inspect", tmp.resolve("missing.torrent").toString());
        assertEquals(1, result.status);
        assertTrue(result.err.startsWith("error:"), result.err);
    }

    @Test
    void inspectReportsAFileThatIsNotATorrent() throws IOException {
        Path junk = tmp.resolve("junk.torrent");
        Files.writeString(junk, "not bencode");
        Result result = run("inspect", junk.toString());
        assertEquals(1, result.status);
        assertTrue(result.err.startsWith("error:"), result.err);
    }

    @Test
    void downloadNeedsAnOutputDirectory() throws IOException {
        Result result = run("download", fixture().toString());
        assertEquals(2, result.status);
        assertTrue(result.err.contains("usage"), result.err);
    }

    @Test
    void downloadRejectsAnOutOfRangePort() throws IOException {
        Result result = run("download", fixture().toString(), "--out", tmp.toString(), "--port", "70000");
        assertEquals(2, result.status);
        assertTrue(result.err.contains("--port"), result.err);
    }

    @Test
    void downloadRejectsAFlagWithoutItsValue() throws IOException {
        Result result = run("download", fixture().toString(), "--out");
        assertEquals(2, result.status);
    }

    @Test
    void magnetNeedsAnOutputDirectory() {
        Result result = run("magnet", "magnet:?xt=urn:btih:7acf8fb590b2060dd9c3146ef770169d593433b0");
        assertEquals(2, result.status);
        assertTrue(result.err.contains("magnet"), result.err);
    }

    @Test
    void magnetRejectsTextThatIsNotAMagnetLink() {
        Result result = run("magnet", "https://example.test/not-a-magnet", "--out", tmp.toString(), "--no-dht");
        assertEquals(1, result.status);
        assertTrue(result.err.contains("not a magnet link"), result.err);
    }

    @Test
    void downloadOfAnAlreadyCompleteFileNeedsNoNetwork() throws IOException {
        byte[] payload = new byte[50000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 7 + 3) & 0xFF);
        }
        Path out = Files.createDirectories(tmp.resolve("out"));
        Files.write(out.resolve(FIXTURE_NAME), payload);

        Result result = run("download", fixture().toString(), "--out", out.toString(), "--no-seed", "--no-dht",
                "--port", String.valueOf(freePort()));

        assertEquals(0, result.status, result.err);
        assertTrue(result.out.contains("download complete"), result.out);
    }
}
