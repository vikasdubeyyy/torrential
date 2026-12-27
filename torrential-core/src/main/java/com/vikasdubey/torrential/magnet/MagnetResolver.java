package com.vikasdubey.torrential.magnet;

import com.vikasdubey.torrential.dht.DhtNode;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerConnection;
import com.vikasdubey.torrential.peer.PeerId;
import com.vikasdubey.torrential.tracker.AnnounceEvent;
import com.vikasdubey.torrential.tracker.AnnounceRequest;
import com.vikasdubey.torrential.tracker.AnnounceResponse;
import com.vikasdubey.torrential.tracker.TrackerUrls;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Set;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.logging.Logger;

/**
 * Turns a magnet link into a {@link Torrent} by fetching its metadata from peers.
 *
 * <p>Peers come from the link's direct {@code x.pe} addresses and from its trackers. Up to
 * {@link #MAX_PARALLEL} peers are asked at once. The first metadata that passes the info-hash check
 * wins, and the other attempts are stopped.
 */
public final class MagnetResolver {

    static final int MAX_PARALLEL = 30;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Logger LOG = Logger.getLogger(MagnetResolver.class.getName());

    private MagnetResolver() {}

    /**
     * Fetches the torrent's metadata.
     *
     * @param listenPort the port announced to the link's trackers
     * @param timeout how long each peer may take to deliver the metadata
     * @return the torrent, with the link's trackers attached
     * @throws IOException if there are no peers, or no peer delivered valid metadata
     */
    public static Torrent resolve(MagnetLink link, PeerId ourId, int listenPort, Duration timeout) throws IOException {
        return resolve(link, ourId, listenPort, timeout, null);
    }

    /**
     * Like {@link #resolve(MagnetLink, PeerId, int, Duration)}, and also asks the DHT for peers
     * when a DHT node is given. Links with no trackers depend on this.
     */
    public static Torrent resolve(MagnetLink link, PeerId ourId, int listenPort, Duration timeout, DhtNode dht)
            throws IOException {
        Set<InetSocketAddress> candidates = new LinkedHashSet<>(link.peers());
        if (dht != null) {
            candidates.addAll(dht.findPeers(link.infoHash()));
        }
        List<URI> trackers = TrackerUrls.supported(link.trackers());
        if (!trackers.isEmpty()) {
            try {
                AnnounceResponse response = TrackerUrls.announce(trackers, new AnnounceRequest(
                        link.infoHash(), ourId, listenPort, 0, 0, 0, AnnounceEvent.STARTED, 50));
                candidates.addAll(response.peers());
            } catch (IOException noTrackerAnswered) {
                // The direct peers may still work, so fall through.
            }
        }
        if (candidates.isEmpty()) {
            throw new IOException("no peers for this magnet link: no tracker or DHT answered and it lists no direct peers");
        }

        byte[] info = fetchFromFirstValidPeer(link.infoHash(), ourId, candidates, timeout);
        return withTrackers(parseInfo(info, link.infoHash()), trackers);
    }

    /** Asks up to {@link #MAX_PARALLEL} peers at once, and returns the first valid info dictionary. */
    private static byte[] fetchFromFirstValidPeer(Sha1Hash infoHash, PeerId ourId,
            Collection<InetSocketAddress> candidates, Duration timeout) throws IOException {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        Set<PeerConnection> active = ConcurrentHashMap.newKeySet();
        CompletionService<byte[]> results = new ExecutorCompletionService<>(pool);
        int submitted = 0;
        try {
            for (InetSocketAddress address : candidates) {
                if (submitted == MAX_PARALLEL) {
                    break;
                }
                results.submit(() -> fetchFrom(address, infoHash, ourId, timeout, active));
                submitted++;
            }

            IOException lastFailure = null;
            for (int i = 0; i < submitted; i++) {
                try {
                    return resultOf(takeNext(results));
                } catch (IOException failure) {
                    LOG.fine("metadata attempt failed: " + failure.getMessage());
                    lastFailure = failure;
                }
            }
            throw new IOException("no peer supplied valid metadata; last error: "
                    + (lastFailure == null ? "none" : lastFailure.getMessage()), lastFailure);
        } finally {
            // Stop the attempts that did not win. Closing their sockets ends their reads at once.
            pool.shutdownNow();
            for (PeerConnection connection : active) {
                closeQuietly(connection);
            }
        }
    }

    /**
     * One attempt against one peer. The connection is registered while the attempt runs, so the
     * winner can close it if the attempt is still going.
     */
    private static byte[] fetchFrom(InetSocketAddress address, Sha1Hash infoHash, PeerId ourId, Duration timeout,
            Set<PeerConnection> active) throws IOException {
        PeerConnection connection = PeerConnection.open(address, infoHash, ourId, CONNECT_TIMEOUT, true);
        active.add(connection);
        try (connection) {
            return MetadataFetcher.fetch(connection, infoHash, timeout);
        } finally {
            active.remove(connection);
        }
    }

    /** The outcome of a finished attempt: its metadata, or the reason it failed. */
    private static byte[] resultOf(Future<byte[]> finished) throws IOException {
        try {
            return finished.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("metadata fetch interrupted");
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            throw cause instanceof IOException io ? io : new IOException(cause);
        }
    }

    private static Future<byte[]> takeNext(CompletionService<byte[]> results) throws IOException {
        try {
            return results.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("metadata fetch interrupted");
        }
    }

    /** Wraps the raw info dictionary in a minimal torrent so the normal parser can check and read it. */
    private static Torrent parseInfo(byte[] info, Sha1Hash infoHash) throws IOException {
        ByteArrayOutputStream wrapped = new ByteArrayOutputStream();
        wrapped.writeBytes("d4:info".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        wrapped.writeBytes(info);
        wrapped.write('e');
        Torrent parsed = TorrentParser.parse(wrapped.toByteArray());
        if (!parsed.infoHash().equals(infoHash)) {
            throw new IOException("metadata does not match the magnet link's info-hash");
        }
        return parsed;
    }

    private static Torrent withTrackers(Torrent parsed, List<URI> trackers) {
        List<String> urls = new ArrayList<>();
        for (URI tracker : trackers) {
            urls.add(tracker.toString());
        }
        return new Torrent(
                urls.isEmpty() ? null : urls.get(0),
                urls.stream().map(List::of).toList(),
                parsed.creationDate(),
                parsed.comment(),
                parsed.createdBy(),
                parsed.infoHash(),
                parsed.info(),
                parsed.infoDictionary(),
                List.of());
    }

    private static void closeQuietly(PeerConnection connection) {
        try {
            connection.close();
        } catch (IOException ignored) {
            // The attempt is being abandoned, so a failure to close does not matter.
        }
    }
}
