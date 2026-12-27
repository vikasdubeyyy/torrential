package com.vikasdubey.torrential.gui.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstanceLinkTest {
    @TempDir
    Path tmp;

    private Path portFile;
    private InstanceLink link;
    private final BlockingQueue<List<String>> received = new LinkedBlockingQueue<>();

    @BeforeEach
    void setUp() throws IOException {
        portFile = tmp.resolve("instance");
        link = InstanceLink.listen(portFile, received::add);
    }

    @AfterEach
    void tearDown() {
        link.close();
    }

    @Test
    void aSecondLaunchHandsItsLinesToTheRunningCopy() throws Exception {
        assertTrue(InstanceLink.forward(portFile, List.of("magnet:?xt=urn:btih:abc", "file:C:/x.torrent")));
        assertEquals(List.of("magnet:?xt=urn:btih:abc", "file:C:/x.torrent"), received.poll(3, TimeUnit.SECONDS));
    }

    @Test
    void severalLaunchesInARowAreAllServed() throws Exception {
        assertTrue(InstanceLink.forward(portFile, List.of("one")));
        assertTrue(InstanceLink.forward(portFile, List.of("two")));
        assertEquals(List.of("one"), received.poll(3, TimeUnit.SECONDS));
        assertEquals(List.of("two"), received.poll(3, TimeUnit.SECONDS));
    }

    @Test
    void aClientWithTheWrongSecretIsIgnored() throws Exception {
        int port = Integer.parseInt(Files.readString(portFile).split("\\R")[0].trim());
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            out.println("not-the-secret");
            out.println("magnet:?xt=urn:btih:evil");
            socket.shutdownOutput();
            assertNull(new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream())).readLine());
        }
        assertNull(received.poll(500, TimeUnit.MILLISECONDS));
    }

    @Test
    void withNoRunningCopyForwardingFailsSoTheCallerStartsNormally() throws Exception {
        link.close();
        assertFalse(Files.exists(portFile), "closing removes the port file");
        assertFalse(InstanceLink.forward(portFile, List.of("x")));
    }

    @Test
    void aLeftoverPortFileFromACrashedCopyIsNotMistakenForARunningOne() throws Exception {
        Path stale = tmp.resolve("stale");
        Files.writeString(stale, "1\nsecret\n");
        assertFalse(InstanceLink.forward(stale, List.of("x")));
        assertFalse(InstanceLink.forward(tmp.resolve("absent"), List.of("x")));
    }
}
