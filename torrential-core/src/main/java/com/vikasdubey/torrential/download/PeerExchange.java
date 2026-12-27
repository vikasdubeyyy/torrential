package com.vikasdubey.torrential.download;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.BencodeException;
import com.vikasdubey.torrential.tracker.CompactPeers;
import java.io.ByteArrayOutputStream;
import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Peer exchange (BEP 11, the {@code ut_pex} extension). Connected peers tell each other about
 * other peers they are connected to, which lets a download find peers the trackers did not list.
 *
 * <p>A peer's message names its peers in compact form: {@code added} for IPv4 and {@code added6}
 * for IPv6, each with a flags string that this client does not use. The learned addresses are
 * untrusted, so callers cap how many they accept.
 */
public final class PeerExchange {

    /** The extension ID we ask peers to use when they send us exchange messages. */
    static final int OUR_ID = 2;

    /** Most addresses we put in one message. The spec allows more, but a short list is enough. */
    static final int MAX_ENTRIES = 50;

    private PeerExchange() {}

    /** Our extended handshake: it tells the peer which ID to use for exchange messages. */
    static byte[] handshake() {
        return Bencode.encode(new BDict(Map.of(
                "m", new BDict(Map.of("ut_pex", new BInteger(OUR_ID))))));
    }

    /** The ID the peer chose for exchange messages, read from its handshake, or 0 if it has none. */
    public static int remoteId(byte[] handshake) {
        try {
            if (Bencode.decodePrefix(handshake).value() instanceof BDict dict
                    && dict.entries().get("m") instanceof BDict supported
                    && supported.entries().get("ut_pex") instanceof BInteger id
                    && id.value() > 0 && id.value() <= 255) {
                return (int) id.value();
            }
        } catch (BencodeException malformed) {
            // A malformed handshake means the peer does not exchange peers with us.
        }
        return 0;
    }

    /** One exchange message listing up to {@link #MAX_ENTRIES} peers, split by address family. */
    public static byte[] message(List<InetSocketAddress> peers) {
        List<InetSocketAddress> shared = peers.size() > MAX_ENTRIES ? peers.subList(0, MAX_ENTRIES) : peers;
        List<InetSocketAddress> ipv4 = new ArrayList<>();
        List<InetSocketAddress> ipv6 = new ArrayList<>();
        for (InetSocketAddress peer : shared) {
            (peer.getAddress() instanceof Inet6Address ? ipv6 : ipv4).add(peer);
        }
        return Bencode.encode(new BDict(Map.of(
                "added", new BString(compact(ipv4, 4)),
                "added.f", new BString(new byte[ipv4.size()]),
                "added6", new BString(compact(ipv6, 16)),
                "added6.f", new BString(new byte[ipv6.size()]))));
    }

    /** The addresses in an exchange message. Anything malformed yields no addresses. */
    public static List<InetSocketAddress> parse(byte[] message) {
        List<InetSocketAddress> peers = new ArrayList<>();
        try {
            if (Bencode.decodePrefix(message).value() instanceof BDict dict) {
                peers.addAll(compactPeers(dict, "added", 4));
                peers.addAll(compactPeers(dict, "added6", 16));
            }
        } catch (BencodeException malformed) {
            return List.of();
        }
        return peers;
    }

    private static List<InetSocketAddress> compactPeers(BDict dict, String key, int addressLength) {
        if (dict.entries().get(key) instanceof BString compact) {
            try {
                return CompactPeers.parse(compact.bytes(), addressLength);
            } catch (RuntimeException malformedLength) {
                return List.of();
            }
        }
        return List.of();
    }

    private static byte[] compact(List<InetSocketAddress> peers, int addressLength) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (InetSocketAddress peer : peers) {
            ByteBuffer entry = ByteBuffer.allocate(addressLength + 2);
            entry.put(peer.getAddress().getAddress());
            entry.putShort((short) peer.getPort());
            out.writeBytes(entry.array());
        }
        return out.toByteArray();
    }
}
