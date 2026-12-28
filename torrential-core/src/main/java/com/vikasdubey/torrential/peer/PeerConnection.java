package com.vikasdubey.torrential.peer;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;

/**
 * An open TCP connection to one peer, past the handshake.
 *
 * <p>Blocking I/O, so callers should use a virtual thread. The handshake uses the timeout
 * passed to {@link #open}. After that, reads use {@link #IDLE_TIMEOUT}, so a silent peer
 * cannot hold a thread indefinitely.
 */
public final class PeerConnection implements Closeable {

    /**
     * Read timeout once the handshake is done. Peers send keep-alives about every two minutes,
     * so a shorter timeout would drop healthy idle connections. The handshake timeout is much shorter.
     */
    public static final Duration IDLE_TIMEOUT = Duration.ofMinutes(3);

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final Handshake remoteHandshake;
    private final InetAddress remoteAddress;
    private final ReentrantLock writeLock = new ReentrantLock();

    private PeerConnection(Socket socket, DataInputStream in, OutputStream out, Handshake remoteHandshake) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.remoteHandshake = remoteHandshake;
        this.remoteAddress = socket.getInetAddress();
    }

    /**
     * Completes the handshake for a peer that connected to us. The peer speaks first, so we read
     * its handshake, check it, and then reply.
     *
     * @throws ProtocolException if the peer asks for a torrent we do not serve, speaks another
     *         protocol, or is this client itself
     */
    public static PeerConnection accept(Socket socket, Sha1Hash infoHash, PeerId ourId, Duration timeout)
            throws IOException {
        return accept(socket, infoHash, ourId, timeout, false);
    }

    /**
     * Like {@link #accept(Socket, Sha1Hash, PeerId, Duration)}, and also advertises extension
     * support (BEP 10) in our reply when {@code extensions} is true.
     */
    public static PeerConnection accept(Socket socket, Sha1Hash infoHash, PeerId ourId, Duration timeout,
            boolean extensions) throws IOException {
        try {
            socket.setSoTimeout(Math.toIntExact(timeout.toMillis()));
            byte[] first = new byte[Handshake.LENGTH];
            try {
                new DataInputStream(socket.getInputStream()).readFully(first);
            } catch (EOFException e) {
                throw new EOFException("peer closed the connection before sending its handshake");
            }
            return accept(socket, first, infoHash, ourId, extensions);
        } catch (IOException | RuntimeException e) {
            closeAfter(socket, e);
            throw e;
        }
    }

    /**
     * Completes the handshake for a peer whose first {@link Handshake#LENGTH} bytes were already
     * read from the socket, by a listener that serves several torrents and chose this one by the
     * info hash in those bytes. Nothing else may have been read from the socket.
     */
    public static PeerConnection accept(Socket socket, byte[] handshakeBytes, Sha1Hash infoHash, PeerId ourId,
            boolean extensions) throws IOException {
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            Handshake remote = Handshake.decode(handshakeBytes);

            if (!remote.infoHash().equals(infoHash)) {
                throw new ProtocolException("peer asked for a torrent we are not serving");
            }
            if (remote.peerId().equals(ourId)) {
                throw new ProtocolException("connected to ourselves");
            }
            OutputStream out = socket.getOutputStream();
            Handshake ours = extensions
                    ? Handshake.withExtensionProtocol(infoHash, ourId)
                    : Handshake.of(infoHash, ourId);
            out.write(ours.encode());
            out.flush();

            socket.setSoTimeout(Math.toIntExact(IDLE_TIMEOUT.toMillis()));
            return new PeerConnection(socket, in, out, remote);
        } catch (IOException | RuntimeException e) {
            closeAfter(socket, e);
            throw e;
        }
    }

    private static void closeAfter(Socket socket, Exception failure) {
        try {
            socket.close();
        } catch (IOException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    /** The address the peer connected from, or the address we connected to. */
    public InetSocketAddress remoteSocketAddress() {
        return (InetSocketAddress) socket.getRemoteSocketAddress();
    }

    public InetAddress remoteAddress() {
        return remoteAddress;
    }

    /**
     * Connects, sends our handshake, and checks the peer's reply.
     *
     * @throws java.net.ConnectException if nothing is listening at the address
     * @throws java.net.SocketTimeoutException if the connect or the reply takes longer than {@code timeout}
     * @throws java.io.EOFException if the peer closes before sending a full handshake
     * @throws ProtocolException if the peer speaks another protocol, serves another torrent,
     *         or is this client itself
     */
    public static PeerConnection open(InetSocketAddress address, Sha1Hash infoHash, PeerId ourId, Duration timeout)
            throws IOException {
        return open(address, infoHash, ourId, timeout, false);
    }

    /**
     * Like {@link #open(InetSocketAddress, Sha1Hash, PeerId, Duration)}, and also advertises
     * extension support (BEP 10) when {@code extensions} is true.
     */
    public static PeerConnection open(InetSocketAddress address, Sha1Hash infoHash, PeerId ourId, Duration timeout,
            boolean extensions) throws IOException {
        int millis = Math.toIntExact(timeout.toMillis());
        Socket socket = new Socket();
        try {
            socket.connect(address, millis);
            socket.setSoTimeout(millis);

            OutputStream out = socket.getOutputStream();
            Handshake ours = extensions
                    ? Handshake.withExtensionProtocol(infoHash, ourId)
                    : Handshake.of(infoHash, ourId);
            out.write(ours.encode());
            out.flush();

            // Keep this buffered stream for the whole connection. The peer may send its bitfield
            // right after the handshake, and those bytes can already be in the buffer.
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            byte[] reply = new byte[Handshake.LENGTH];
            try {
                in.readFully(reply);
            } catch (EOFException e) {
                throw new EOFException("peer closed the connection before finishing its handshake");
            }
            Handshake remote = Handshake.decode(reply);

            if (!remote.infoHash().equals(infoHash)) {
                throw new ProtocolException("peer is serving a different torrent");
            }
            if (remote.peerId().equals(ourId)) {
                throw new ProtocolException("connected to ourselves");
            }
            socket.setSoTimeout(Math.toIntExact(IDLE_TIMEOUT.toMillis()));
            return new PeerConnection(socket, in, out, remote);
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    /** The handshake the peer sent back, already checked against our info-hash. */
    public Handshake remoteHandshake() {
        return remoteHandshake;
    }

    /**
     * Sends one message and flushes it. Safe to call from several threads, and each message
     * is written whole.
     */
    public void send(PeerMessage message) throws IOException {
        byte[] frame = PeerMessageCodec.encode(message);
        writeLock.lock();
        try {
            out.write(frame);
            out.flush();
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Reads the next message. Call from one thread only. Blocks until a message arrives, or
     * until {@link #IDLE_TIMEOUT} passes with nothing from the peer.
     */
    public PeerMessage receive() throws IOException {
        return PeerMessageCodec.read(in);
    }

    /**
     * Waits up to {@code wait} for the next message. Returns {@code null} if the peer sends
     * nothing in that time. The wait applies only to the first byte of a frame. Once a frame
     * has started, the rest is read with {@link #IDLE_TIMEOUT}, so a frame is never cut in half.
     * Call from one thread only.
     *
     * @throws EOFException if the peer has closed the connection
     */
    public PeerMessage receive(Duration wait) throws IOException {
        socket.setSoTimeout(Math.max(1, Math.toIntExact(wait.toMillis())));
        int first;
        try {
            first = in.read();
        } catch (SocketTimeoutException silent) {
            return null;
        } finally {
            socket.setSoTimeout(Math.toIntExact(IDLE_TIMEOUT.toMillis()));
        }
        if (first < 0) {
            throw new EOFException("peer closed the connection");
        }
        return PeerMessageCodec.readAfter(first, in);
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
