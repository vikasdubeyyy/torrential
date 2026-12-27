package com.vikasdubey.torrential.tracker;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Reads the bencoded body of a tracker's announce reply. */
final class AnnounceResponseParser {

    private AnnounceResponseParser() {}

    static AnnounceResponse parse(BValue value) {
        BDict root = dict(value, "tracker response");

        BValue failure = root.entries().get("failure reason");
        if (failure != null) {
            throw new TrackerException("tracker refused the announce: " + text(failure, "failure reason"));
        }

        long interval = integer(require(root, "interval"), "interval");
        if (interval < 0 || interval > Integer.MAX_VALUE) {
            throw new TrackerException("'interval' is out of range: " + interval);
        }

        BValue warning = root.entries().get("warning message");
        return new AnnounceResponse(
                (int) interval,
                peers(root),
                optionalCount(root, "complete"),
                optionalCount(root, "incomplete"),
                warning == null ? null : text(warning, "warning message"));
    }

    private static List<InetSocketAddress> peers(BDict root) {
        BValue peers = require(root, "peers");
        List<InetSocketAddress> result = new ArrayList<>();
        if (peers instanceof BString compact) {
            result.addAll(CompactPeers.parse(compact.bytes(), CompactPeers.IPV4_ADDRESS_LENGTH));
        } else if (peers instanceof BList list) {
            for (BValue entry : list.items()) {
                dictionaryPeer(dict(entry, "peer entry")).ifPresent(result::add);
            }
        } else {
            throw new TrackerException("'peers' must be a byte string or a list");
        }

        // peers6 is a separate key, so IPv6 peers are added alongside either form of peers.
        BValue peers6 = root.entries().get("peers6");
        if (peers6 instanceof BString compact6) {
            result.addAll(CompactPeers.parse(compact6.bytes(), CompactPeers.IPV6_ADDRESS_LENGTH));
        }
        return result;
    }

    /**
     * The non-compact form from the original BEP 3. The IP may be a literal address or a
     * hostname. Hostnames are resolved, which can block briefly, but this form is rare.
     * Entries with an unusable IP or port are skipped rather than failing the whole reply.
     */
    private static Optional<InetSocketAddress> dictionaryPeer(BDict entry) {
        BValue ip = entry.entries().get("ip");
        BValue port = entry.entries().get("port");
        if (!(ip instanceof BString ipText) || !(port instanceof BInteger portNumber)) {
            return Optional.empty();
        }
        if (portNumber.value() < 1 || portNumber.value() > 65535) {
            return Optional.empty();
        }
        try {
            InetAddress address = InetAddress.getByName(ipText.asString());
            return Optional.of(new InetSocketAddress(address, (int) portNumber.value()));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }

    private static int optionalCount(BDict root, String key) {
        BValue value = root.entries().get(key);
        if (value == null) {
            return 0;
        }
        long count = integer(value, key);
        return count < 0 ? 0 : (int) Math.min(count, Integer.MAX_VALUE);
    }

    private static BValue require(BDict dict, String key) {
        BValue value = dict.entries().get(key);
        if (value == null) {
            throw new TrackerException("tracker response is missing '" + key + "'");
        }
        return value;
    }

    private static BDict dict(BValue value, String what) {
        if (value instanceof BDict dict) {
            return dict;
        }
        throw new TrackerException(what + " must be a dictionary");
    }

    private static long integer(BValue value, String what) {
        if (value instanceof BInteger integer) {
            return integer.value();
        }
        throw new TrackerException("'" + what + "' must be an integer");
    }

    private static String text(BValue value, String what) {
        if (!(value instanceof BString string)) {
            throw new TrackerException("'" + what + "' must be a byte string");
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(string.bytes()))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new TrackerException("'" + what + "' is not valid UTF-8");
        }
    }
}
