package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.Handshake;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Scripted peers on loopback, one server socket each, serving one connection apiece.
 * Each peer has a behaviour and a set of pieces, so tests can build a swarm with
 * honest, corrupting, and choking peers.
 */
final class FakeSwarm implements AutoCloseable {

    enum Behaviour {
        /** Serves every block correctly. */
        HONEST,
        /** Flips the first byte of every block, so the hash check fails. */
        CORRUPT,
        /** Chokes us instead of answering the first request. */
        CHOKE_ON_REQUEST
    }

    /**
     * A scripted peer. {@code extensions} says whether it supports the extension protocol, and
     * {@code advertise} lists the indexes of other peers in the swarm that it shares by peer exchange.
     */
    record Peer(Behaviour behaviour, BitSet pieces, boolean extensions, List<Integer> advertise) {

        static Peer of(Behaviour behaviour, int... pieces) {
            BitSet set = new BitSet();
            for (int piece : pieces) {
                set.set(piece);
            }
            return new Peer(behaviour, set, false, List.of());
        }

        static Peer all(Behaviour behaviour, int pieceCount) {
            BitSet set = new BitSet();
            set.set(0, pieceCount);
            return new Peer(behaviour, set, false, List.of());
        }

        /** This peer, with peer exchange on, sharing the peers at the given indexes. */
        Peer sharing(int... peerIndexes) {
            List<Integer> indexes = new ArrayList<>();
            for (int index : peerIndexes) {
                indexes.add(index);
            }
            return new Peer(behaviour, pieces, true, indexes);
        }
    }

    private static final PeerId PEER_ID = new PeerId("-XX0001-333333333333".getBytes(StandardCharsets.US_ASCII));

    private final Sha1Hash infoHash;
    private final byte[] payload;
    private final int pieceLength;
    private final int pieceCount;
    private final List<ServerSocket> servers = new ArrayList<>();
    private final List<InetSocketAddress> addresses = new ArrayList<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentLinkedQueue<Integer> requests = new ConcurrentLinkedQueue<>();

    private final ConcurrentLinkedQueue<String> reports = new ConcurrentLinkedQueue<>();

    FakeSwarm(Torrent torrent, byte[] payload, List<Peer> peers) throws IOException {
        this.infoHash = torrent.infoHash();
        this.payload = payload;
        this.pieceLength = torrent.info().pieceLength();
        this.pieceCount = torrent.info().pieceCount();
        for (Peer peer : peers) {
            ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            servers.add(server);
            addresses.add(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()));
            threads.submit(() -> serveOne(server, peer));
        }
    }

    /** One address per peer, in the order the peers were given. */
    List<InetSocketAddress> addresses() {
        return addresses;
    }

    /** Every piece index any peer was asked for, in the order the requests arrived. */
    List<Integer> requestedPieces() {
        return new ArrayList<>(requests);
    }

    /**
     * What the downloader said it has, in order: "bitfield 0,1" or "have 2". Complete once the
     * swarm is closed.
     */
    List<String> reports() {
        return new ArrayList<>(reports);
    }

    private void record(byte[] bits) {
        List<String> set = new ArrayList<>();
        for (int i = 0; i < pieceCount; i++) {
            if ((bits[i >> 3] & (0x80 >>> (i & 7))) != 0) {
                set.add(String.valueOf(i));
            }
        }
        reports.add("bitfield " + String.join(",", set));
    }

    private void serveOne(ServerSocket server, Peer peer) {
        try (Socket socket = server.accept()) {
            speak(socket, peer);
        } catch (IOException expectedWhenTheEngineHangsUp) {
            // Closing a connection is how the engine ends a session. That is the normal end here.
        }
    }

    private void speak(Socket socket, Peer peer) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        OutputStream out = socket.getOutputStream();
        in.readFully(new byte[Handshake.LENGTH]);
        Handshake ours = peer.extensions()
                ? Handshake.withExtensionProtocol(infoHash, PEER_ID)
                : Handshake.of(infoHash, PEER_ID);
        send(out, ours.encode());
        send(out, frame(5, bitfield(peer.pieces())));
        if (peer.extensions()) {
            // Our extension handshake. It says we use ID 1 for ut_pex, which the downloader does not rely on.
            send(out, extended(0, Bencode.encode(new BDict(Map.of(
                    "m", new BDict(Map.of("ut_pex", new BInteger(1))))))));
        }

        while (true) {
            Frame frame = read(in);
            switch (frame.id()) {
                case 2 -> {
                    send(out, frame(1, new byte[0]));   // interested: unchoke
                    sharePeers(out, peer);
                }
                case 6 -> answer(out, frame.payload(), peer.behaviour());
                case 4 -> reports.add("have " + ByteBuffer.wrap(frame.payload()).getInt());
                case 5 -> record(frame.payload());
                default -> { }
            }
        }
    }

    /** Sends the downloader a peer exchange message, naming the peers this one is set to share. */
    private void sharePeers(OutputStream out, Peer peer) throws IOException {
        if (!peer.extensions() || peer.advertise().isEmpty()) {
            return;
        }
        List<InetSocketAddress> shared = new ArrayList<>();
        for (int index : peer.advertise()) {
            shared.add(addresses.get(index));
        }
        // The downloader's extension handshake names ID 2 for exchange messages, so we use it.
        send(out, extended(PeerExchange.OUR_ID, PeerExchange.message(shared)));
    }

    /** An extension message: length, ID 20, the extension ID, then the body. */
    private static byte[] extended(int extendedId, byte[] body) {
        return ByteBuffer.allocate(4 + 1 + 1 + body.length)
                .putInt(2 + body.length)
                .put((byte) 20)
                .put((byte) extendedId)
                .put(body)
                .array();
    }

    private void answer(OutputStream out, byte[] request, Behaviour behaviour) throws IOException {
        ByteBuffer fields = ByteBuffer.wrap(request);
        int index = fields.getInt();
        int begin = fields.getInt();
        int length = fields.getInt();
        requests.add(index);
        if (behaviour == Behaviour.CHOKE_ON_REQUEST) {
            send(out, frame(0, new byte[0]));
            return;
        }
        byte[] block = Torrents.slice(payload, index * pieceLength + begin, length);
        if (behaviour == Behaviour.CORRUPT) {
            block[0] ^= (byte) 0xFF;
        }
        ByteBuffer piece = ByteBuffer.allocate(8 + block.length).putInt(index).putInt(begin).put(block);
        send(out, frame(7, piece.array()));
    }

    private byte[] bitfield(BitSet pieces) {
        byte[] bits = new byte[(pieceCount + 7) / 8];
        for (int i = pieces.nextSetBit(0); i >= 0 && i < pieceCount; i = pieces.nextSetBit(i + 1)) {
            bits[i >> 3] |= (byte) (0x80 >>> (i & 7));
        }
        return bits;
    }

    private record Frame(int id, byte[] payload) {}

    private static Frame read(DataInputStream in) throws IOException {
        int length = in.readInt();
        int id = in.readUnsignedByte();
        byte[] payload = new byte[length - 1];
        in.readFully(payload);
        return new Frame(id, payload);
    }

    private static byte[] frame(int id, byte[] payload) {
        return ByteBuffer.allocate(5 + payload.length).putInt(1 + payload.length).put((byte) id).put(payload).array();
    }

    private static void send(OutputStream out, byte[] bytes) throws IOException {
        out.write(bytes);
        out.flush();
    }

    @Override
    public void close() throws IOException {
        for (ServerSocket server : servers) {
            server.close();
        }
        threads.close();
    }
}
