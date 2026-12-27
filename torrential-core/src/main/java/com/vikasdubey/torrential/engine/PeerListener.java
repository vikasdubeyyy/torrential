package com.vikasdubey.torrential.engine;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.Handshake;
import com.vikasdubey.torrential.upload.TorrentSeeder;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

/**
 * One TCP port for every torrent. A peer that connects says which torrent it wants in the first
 * message it sends, so the listener reads that message, picks the {@link TorrentSeeder} registered
 * for the info hash, and hands the connection over. This is what lets one forwarded port serve a
 * whole list of torrents.
 */
final class PeerListener implements Closeable {

    private static final int HANDSHAKE_TIMEOUT_MILLIS = 10_000;
    private static final int INFO_HASH_OFFSET = 28;

    private static final Logger LOG = Logger.getLogger(PeerListener.class.getName());

    private final ServerSocket server;
    private final Map<Sha1Hash, TorrentSeeder> seeders = new ConcurrentHashMap<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

    /** @param port the port to listen on, or 0 for any free port */
    PeerListener(int port) throws IOException {
        this.server = new ServerSocket(port);
        threads.submit(this::acceptLoop);
    }

    int port() {
        return server.getLocalPort();
    }

    void register(Sha1Hash infoHash, TorrentSeeder seeder) {
        seeders.put(infoHash, seeder);
    }

    /** Stops routing to {@code seeder}. A newer seeder registered for the same torrent is left alone. */
    void unregister(Sha1Hash infoHash, TorrentSeeder seeder) {
        seeders.remove(infoHash, seeder);
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            Socket socket;
            try {
                socket = server.accept();
            } catch (IOException closed) {
                return;
            }
            try {
                threads.submit(() -> route(socket));
            } catch (RuntimeException shuttingDown) {
                closeQuietly(socket);
                return;
            }
        }
    }

    /** Reads the peer's handshake and passes the connection to the torrent it asks for. */
    private void route(Socket socket) {
        try {
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MILLIS);
            byte[] first = new byte[Handshake.LENGTH];
            new DataInputStream(socket.getInputStream()).readFully(first);
            Sha1Hash infoHash = new Sha1Hash(Arrays.copyOfRange(first, INFO_HASH_OFFSET, INFO_HASH_OFFSET + Sha1Hash.LENGTH));
            TorrentSeeder seeder = seeders.get(infoHash);
            if (seeder == null) {
                closeQuietly(socket);
                return;
            }
            seeder.accept(socket, first);
        } catch (IOException | RuntimeException badPeer) {
            LOG.fine("dropped an incoming connection: " + badPeer.getMessage());
            closeQuietly(socket);
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        threads.close();
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Refusing a connection is best effort.
        }
    }
}
