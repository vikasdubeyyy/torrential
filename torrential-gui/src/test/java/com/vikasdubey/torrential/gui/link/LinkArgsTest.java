package com.vikasdubey.torrential.gui.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinkArgsTest {
    @TempDir
    Path tmp;

    @Test
    void picksMagnetLinksAndExistingTorrentFilesAndSkipsTheRest() throws IOException {
        Path real = Files.write(tmp.resolve("a.torrent"), new byte[] {1});
        LinkArgs.Links links = LinkArgs.parse(List.of("--demo", "MAGNET:?xt=urn:btih:abc", real.toString(),
                tmp.resolve("missing.torrent").toString(), "notes.txt", "--add=x.torrent"));
        assertEquals(List.of("MAGNET:?xt=urn:btih:abc"), links.magnets());
        assertEquals(List.of(real), links.files());
    }

    @Test
    void nothingUsableIsEmpty() {
        assertTrue(LinkArgs.parse(List.of("--demo", "hello")).isEmpty());
        assertTrue(LinkArgs.parse(List.of()).isEmpty());
    }

    @Test
    void linesRoundTripAndAnEmptyLaunchAsksForFocus() throws IOException {
        Path real = Files.write(tmp.resolve("b.torrent"), new byte[] {1});
        LinkArgs.Links links = new LinkArgs.Links(List.of(real), List.of("magnet:?xt=urn:btih:abc"));
        assertEquals(links, LinkArgs.fromLines(LinkArgs.toLines(links)));
        assertEquals(List.of(LinkArgs.FOCUS), LinkArgs.toLines(new LinkArgs.Links(List.of(), List.of())));
    }

    @Test
    void linesItDoesNotUnderstandAreDropped() {
        LinkArgs.Links links = LinkArgs.fromLines(List.of(LinkArgs.FOCUS, "rm -rf /", "magnet:?xt=urn:btih:abc"));
        assertEquals(List.of("magnet:?xt=urn:btih:abc"), links.magnets());
        assertFalse(links.files().iterator().hasNext());
    }
}
