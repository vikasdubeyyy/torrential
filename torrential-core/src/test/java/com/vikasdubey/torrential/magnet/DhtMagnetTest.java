package com.vikasdubey.torrential.magnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.bencode.Bencode;
import com.vikasdubey.torrential.bencode.ByteSpan;
import com.vikasdubey.torrential.bencode.SpannedValue;
import com.vikasdubey.torrential.dht.DhtNode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A magnet link with no trackers and no direct peers, resolved through the DHT alone. */
class DhtMagnetTest {

    private static final PeerId OUR_ID = new PeerId("-TR0001-616161616161".getBytes(StandardCharsets.US_ASCII));
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final byte[] INFO;
    private static final Sha1Hash INFO_HASH;

    static {
        try (InputStream in = DhtMagnetTest.class.getResourceAsStream(
                "/torrents/debian-13.7.0-amd64-netinst.iso.torrent")) {
            byte[] torrent = in.readAllBytes();
            SpannedValue spanned = Bencode.decodeWithSpans(torrent);
            ByteSpan info = spanned.topLevelSpans().get("info");
            INFO = info.slice(torrent);
            INFO_HASH = Sha1Hash.of(INFO);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private final List<DhtNode> nodes = new ArrayList<>();

    @BeforeEach
    void startNodes() throws IOException {
        for (int i = 0; i < 3; i++) {
            DhtNode node = new DhtNode(0);
            node.start();
            nodes.add(node);
        }
    }

    @AfterEach
    void stopNodes() {
        nodes.forEach(DhtNode::close);
    }

    @Test
    void resolvesAMagnetLinkThroughTheDht() throws Exception {
        InetSocketAddress seed = new InetSocketAddress(InetAddress.getLoopbackAddress(), nodes.get(0).port());
        nodes.get(1).bootstrap(List.of(seed));
        nodes.get(2).bootstrap(List.of(seed));

        try (FakeMetadataPeer peer = new FakeMetadataPeer(INFO_HASH, INFO, FakeMetadataPeer.Behaviour.GOOD)) {
            // The metadata peer is announced to the DHT, as a seeding client would do.
            assertTrue(nodes.get(2).announce(INFO_HASH, peer.address().getPort()) >= 1, "the announcement was accepted");

            MagnetLink link = MagnetLink.parse("magnet:?xt=urn:btih:" + INFO_HASH.hex());
            Torrent torrent = MagnetResolver.resolve(link, OUR_ID, 6881, TIMEOUT, nodes.get(1));

            assertEquals(INFO_HASH, torrent.infoHash());
            assertEquals("debian-13.7.0-amd64-netinst.iso", torrent.info().name());
        }
    }
}
