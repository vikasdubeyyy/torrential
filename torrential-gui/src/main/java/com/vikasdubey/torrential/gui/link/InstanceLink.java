package com.vikasdubey.torrential.gui.link;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;

/**
 * Lets a second launch hand its magnet link or file to the copy that is already running, instead of opening a second
 * window on the same data folder. The running copy listens on a loopback port and writes the port and a random secret
 * to a small file; a new launch reads that file, sends the secret and one item per line, and exits.
 *
 * <p>The secret matters: any web page can make a browser send a request to a local port, but it cannot read the file,
 * so without the secret a page could not make the app add a torrent.
 */
public final class InstanceLink implements AutoCloseable {
    private static final int MAX_LINES = 100;
    private static final int MAX_LINE_LENGTH = 8192;
    private static final int TIMEOUT_MILLIS = 2_000;

    private final Path portFile;
    private final String secret;
    private final ServerSocket server;
    private final Consumer<List<String>> onItems;
    private volatile boolean closed;

    private InstanceLink(Path portFile, String secret, ServerSocket server, Consumer<List<String>> onItems) {
        this.portFile = portFile;
        this.secret = secret;
        this.server = server;
        this.onItems = onItems;
    }

    /**
     * Starts listening and publishes the port. {@code onItems} is called on a background thread with the lines a later
     * launch sent, so the caller must hop to its own thread.
     */
    public static InstanceLink listen(Path portFile, Consumer<List<String>> onItems) throws IOException {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        String secret = HexFormat.of().formatHex(bytes);
        ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
        InstanceLink link = new InstanceLink(portFile, secret, server, onItems);
        Files.writeString(portFile, server.getLocalPort() + "\n" + secret + "\n", StandardCharsets.UTF_8);
        Thread thread = new Thread(link::acceptLoop, "instance-link");
        thread.setDaemon(true);
        thread.start();
        return link;
    }

    /**
     * Sends the lines to the running copy. True when one answered and took them; false when none is running, which
     * includes a leftover port file from a copy that crashed.
     */
    public static boolean forward(Path portFile, List<String> lines) {
        String[] info;
        try {
            info = Files.readString(portFile, StandardCharsets.UTF_8).split("\\R");
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (info.length < 2) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), Integer.parseInt(info[0].trim())),
                    TIMEOUT_MILLIS);
            socket.setSoTimeout(TIMEOUT_MILLIS);
            PrintWriter out = new PrintWriter(socket.getOutputStream(), false, StandardCharsets.UTF_8);
            out.println(info[1].trim());
            for (String line : lines) {
                out.println(line);
            }
            out.flush();
            socket.shutdownOutput();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            return "ok".equals(in.readLine());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private void acceptLoop() {
        while (!closed) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(TIMEOUT_MILLIS);
                serve(socket);
            } catch (IOException e) {
                if (closed) {
                    return;
                }
                // A client that hung up or timed out must not stop the next one from being served.
            }
        }
    }

    private void serve(Socket socket) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String first = readLine(in);
        if (first == null || !constantTimeEquals(first, secret)) {
            return;
        }
        List<String> lines = new ArrayList<>();
        String line;
        while (lines.size() < MAX_LINES && (line = readLine(in)) != null) {
            if (!line.isBlank()) {
                lines.add(line.trim());
            }
        }
        PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
        out.println("ok");
        onItems.accept(List.copyOf(lines));
    }

    /** One line, or null at the end; a line longer than the limit is cut off so a bad client cannot fill memory. */
    private static String readLine(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                return sb.toString().stripTrailing();
            }
            if (sb.length() < MAX_LINE_LENGTH) {
                sb.append((char) c);
            }
        }
        return sb.length() == 0 ? null : sb.toString().stripTrailing();
    }

    private static boolean constantTimeEquals(String a, String b) {
        return java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** Stops listening and removes the port file, so a later launch does not try a dead port. */
    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException e) {
            // Closing a socket that is already gone is fine.
        }
        try {
            String current = Files.exists(portFile) ? Files.readString(portFile, StandardCharsets.UTF_8) : "";
            if (current.contains(secret)) {
                Files.deleteIfExists(portFile);
            }
        } catch (IOException e) {
            // A leftover file is harmless: forward() treats an unanswered port as no instance.
        }
    }
}
