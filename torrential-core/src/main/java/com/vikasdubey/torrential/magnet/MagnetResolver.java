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
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/**
 * Turns a magnet link into a {@link Torrent} by fetching its metadata.
 *
 * <p>Every way of finding the metadata runs at the same time, and the first valid answer wins:
 * <ul>
 *   <li>the link's exact source ({@code xs}): the {@code .torrent} file itself, over HTTP or HTTPS;</li>
 *   <li>the link's direct peers ({@code x.pe});</li>
 *   <li>each of the link's trackers, asked independently, so a dead tracker costs nothing;</li>
 *   <li>the DHT, as soon as it is ready. Nothing waits for it.</li>
 * </ul>
 * Peers are asked for the metadata {@link #MAX_PARALLEL} at a time, and as each attempt fails the next candidate takes its
 * place, so every peer that is heard of gets a turn, not only the first few. A search can repeat: trackers and the DHT are
 * asked again at an interval until the metadata arrives or the time is up, because a swarm that has no reachable peer
 * this minute may have one the next.
 *
 * <p>Nothing a peer or a web server sends is trusted: metadata is accepted only when it hashes to the link's info-hash.
 */
public final class MagnetResolver {

    static final int MAX_PARALLEL = 30;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration EXACT_SOURCE_TIMEOUT = Duration.ofSeconds(15);
    /** A {@code .torrent} file bigger than this is refused. Real ones are a few hundred kilobytes at most. */
    private static final int MAX_TORRENT_FILE_BYTES = 8 * 1024 * 1024;
    /** A peer that failed is tried again, in a repeating search, only after this long. */
    private static final long RETRY_PEER_AFTER_NANOS = Duration.ofSeconds(60).toNanos();
    private static final Logger LOG = Logger.getLogger(MagnetResolver.class.getName());

    private MagnetResolver() {}

    /**
     * How long to look and whether to keep asking.
     *
     * @param peerTimeout how long one peer may take to deliver the metadata once connected
     * @param overall the longest the whole search may last
     * @param askAgainEvery how often trackers and the DHT are asked again, or {@code null} to ask each once
     */
    public record Search(Duration peerTimeout, Duration overall, Duration askAgainEvery) {
        /** One pass: ask each source once, try each peer once, and stop when nothing is left to try. */
        public static Search once(Duration peerTimeout) {
            return new Search(peerTimeout, Duration.ofMinutes(10), null);
        }

        boolean repeats() {
            return askAgainEvery != null && !askAgainEvery.isZero() && !askAgainEvery.isNegative();
        }
    }

    /**
     * Fetches the torrent's metadata in one pass, without the DHT.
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
        return resolve(link, ourId, listenPort, Search.once(timeout),
                dht == null ? null : CompletableFuture.completedFuture(dht));
    }

    /**
     * The full search. {@code dht} may still be starting up: its lookup begins the moment it is ready, and everything
     * else goes ahead without it. Pass {@code null} for no DHT.
     *
     * @throws IOException if no peer or source delivered valid metadata in time, or the thread is interrupted
     */
    public static Torrent resolve(MagnetLink link, PeerId ourId, int listenPort, Search search,
            Future<DhtNode> dht) throws IOException {
        List<URI> trackers = TrackerUrls.supported(link.trackers());
        boolean anyWayToLook = !link.peers().isEmpty() || !trackers.isEmpty() || dht != null
                || !link.exactSources().isEmpty();
        if (!anyWayToLook) {
            throw new IOException("no peers for this magnet link: no tracker or DHT answered and it lists no direct peers");
        }
        try (Run run = new Run(link, ourId, listenPort, search, trackers)) {
            return run.search(dht);
        }
    }

    /** One search. Owns the threads and connections it starts, and ends them all when closed. */
    private static final class Run implements AutoCloseable {
        private final MagnetLink link;
        private final PeerId ourId;
        private final int listenPort;
        private final Search search;
        private final List<URI> trackers;

        private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        private final BlockingQueue<InetSocketAddress> queue = new LinkedBlockingQueue<>();
        private final Map<InetSocketAddress, Long> lastQueued = new ConcurrentHashMap<>();
        private final Set<PeerConnection> active = ConcurrentHashMap.newKeySet();
        private final Semaphore slots = new Semaphore(MAX_PARALLEL);
        private final CompletableFuture<Torrent> done = new CompletableFuture<>();
        /** Ways of finding peers that are still working. When none is, and nothing is queued, the search has run dry. */
        private final AtomicInteger sources = new AtomicInteger();
        private final AtomicInteger attempts = new AtomicInteger();
        private final AtomicInteger peersTried = new AtomicInteger();
        private final AtomicReference<String> lastFailure = new AtomicReference<>();

        Run(MagnetLink link, PeerId ourId, int listenPort, Search search, List<URI> trackers) {
            this.link = link;
            this.ourId = ourId;
            this.listenPort = listenPort;
            this.search = search;
            this.trackers = trackers;
        }

        Torrent search(Future<DhtNode> dht) throws IOException {
            long deadline = System.nanoTime() + search.overall().toNanos();
            offerAll(link.peers());
            for (String exact : link.exactSources()) {
                startSource(() -> fetchExactSource(exact));
            }
            for (URI tracker : trackers) {
                startSource(() -> askTracker(tracker));
            }
            if (dht != null) {
                startSource(() -> askDht(dht, deadline));
            }

            try {
                while (!done.isDone()) {
                    if (System.nanoTime() - deadline >= 0) {
                        throw failure(true);
                    }
                    InetSocketAddress next = queue.poll(100, TimeUnit.MILLISECONDS);
                    if (next != null) {
                        // A free slot is waited for here, so the candidates behind this one stay in line.
                        while (!slots.tryAcquire(100, TimeUnit.MILLISECONDS)) {
                            if (done.isDone() || System.nanoTime() - deadline >= 0) {
                                break;
                            }
                        }
                        if (!done.isDone() && System.nanoTime() - deadline < 0) {
                            attempt(next);
                        } else if (!done.isDone()) {
                            throw failure(true);
                        }
                    } else if (isDry()) {
                        // The winning attempt completes the result before it counts itself out, so by the time the
                        // counters read zero the result is already there. Look again before giving up.
                        if (done.isDone()) {
                            break;
                        }
                        throw failure(false);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("metadata search interrupted");
            }
            return result();
        }

        /** Nothing is looking for peers, nothing is queued and nothing is in flight: there is nothing left to try. */
        private boolean isDry() {
            int working = sources.get();
            int inFlight = attempts.get();
            return working == 0 && inFlight == 0 && queue.isEmpty();
        }

        private Torrent result() throws IOException {
            try {
                return done.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("metadata search interrupted");
            } catch (ExecutionException e) {
                throw new IOException(e.getCause());
            }
        }

        private IOException failure(boolean timedOut) {
            String tail = timedOut ? "; gave up after " + search.overall().toSeconds() + " seconds" : "";
            if (peersTried.get() == 0) {
                return new IOException("no peers for this magnet link: no tracker or DHT answered and it lists no direct peers" + tail);
            }
            return new IOException("no peer supplied valid metadata; last error: " + lastFailure.get()
                    + " (" + peersTried.get() + " peers tried)" + tail);
        }

        // ------------------------------------------------------------------ finding peers

        private void startSource(Runnable work) {
            sources.incrementAndGet();
            pool.submit(() -> {
                try {
                    work.run();
                } catch (RuntimeException unexpected) {
                    LOG.log(java.util.logging.Level.FINE, "a source of peers failed", unexpected);
                } finally {
                    sources.decrementAndGet();
                }
            });
        }

        /** Queues addresses not seen lately. A repeating search lets an old failure be tried again after a while. */
        private void offerAll(Collection<InetSocketAddress> addresses) {
            long now = System.nanoTime();
            for (InetSocketAddress address : addresses) {
                Long before = lastQueued.get(address);
                if (before == null || (search.repeats() && now - before > RETRY_PEER_AFTER_NANOS)) {
                    lastQueued.put(address, now);
                    queue.offer(address);
                }
            }
        }

        private void askTracker(URI tracker) {
            boolean first = true;
            do {
                try {
                    AnnounceResponse response = TrackerUrls.announce(List.of(tracker), new AnnounceRequest(
                            link.infoHash(), ourId, listenPort, 0, 0, 0,
                            first ? AnnounceEvent.STARTED : AnnounceEvent.NONE, 50));
                    offerAll(response.peers());
                } catch (IOException noAnswer) {
                    LOG.fine("tracker " + tracker + " gave no peers: " + noAnswer.getMessage());
                }
                first = false;
            } while (search.repeats() && pause());
        }

        private void askDht(Future<DhtNode> dht, long deadline) {
            DhtNode node;
            try {
                long remaining = Math.max(1, deadline - System.nanoTime());
                node = dht.get(remaining, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException | TimeoutException | RuntimeException notAvailable) {
                LOG.fine("DHT not available for this magnet link: " + notAvailable);
                return;
            }
            if (node == null) {
                return;
            }
            do {
                offerAll(node.findPeers(link.infoHash()));
            } while (search.repeats() && pause());
        }

        /** Waits before asking again. False when the search is over, so the loop ends. */
        private boolean pause() {
            try {
                done.get(search.askAgainEvery().toNanos(), TimeUnit.NANOSECONDS);
                return false;
            } catch (TimeoutException stillSearching) {
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (ExecutionException | RuntimeException finished) {
                return false;
            }
        }

        // ------------------------------------------------------------------ the exact source

        /** Fetches the {@code .torrent} file the link points at, and accepts it only if it is the right torrent. */
        private void fetchExactSource(String address) {
            try {
                HttpClient http = HttpClient.newBuilder().connectTimeout(EXACT_SOURCE_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NORMAL).build();
                HttpRequest request = HttpRequest.newBuilder(URI.create(address)).timeout(EXACT_SOURCE_TIMEOUT).GET().build();
                HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream body = response.body()) {
                    if (response.statusCode() != 200) {
                        LOG.fine("exact source " + address + " answered " + response.statusCode());
                        return;
                    }
                    byte[] bytes = body.readNBytes(MAX_TORRENT_FILE_BYTES + 1);
                    if (bytes.length > MAX_TORRENT_FILE_BYTES) {
                        LOG.fine("exact source " + address + " sent more than " + MAX_TORRENT_FILE_BYTES + " bytes");
                        return;
                    }
                    Torrent parsed = TorrentParser.parse(bytes);
                    if (!parsed.infoHash().equals(link.infoHash())) {
                        LOG.fine("exact source " + address + " is a different torrent");
                        return;
                    }
                    done.complete(withLinkHints(parsed));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException failed) {
                LOG.fine("exact source " + address + " failed: " + failed.getMessage());
            }
        }

        // ------------------------------------------------------------------ asking peers

        private void attempt(InetSocketAddress address) {
            attempts.incrementAndGet();
            peersTried.incrementAndGet();
            pool.submit(() -> {
                try {
                    byte[] info = fetchFrom(address);
                    done.complete(withLinkHints(parseInfo(info, link.infoHash())));
                } catch (IOException | RuntimeException failed) {
                    // Some exceptions carry no message; the type is then the only clue as to what went wrong.
                    String why = failed.getMessage() != null ? failed.getMessage() : failed.toString();
                    LOG.log(java.util.logging.Level.FINE, "metadata attempt failed: " + why, failed);
                    lastFailure.set(why);
                } finally {
                    attempts.decrementAndGet();
                    slots.release();
                }
            });
        }

        /**
         * One attempt against one peer. The connection is registered while the attempt runs, so the search can close it
         * if the attempt is still going when another one wins.
         */
        private byte[] fetchFrom(InetSocketAddress address) throws IOException {
            PeerConnection connection = PeerConnection.open(address, link.infoHash(), ourId, CONNECT_TIMEOUT, true);
            active.add(connection);
            try (connection) {
                return MetadataFetcher.fetch(connection, link.infoHash(), search.peerTimeout());
            } finally {
                active.remove(connection);
            }
        }

        /**
         * Gives the torrent the hints the link carried: its trackers, each as a tier of its own after any the torrent has,
         * and its web seeds. A torrent that came from peers has neither of its own.
         */
        private Torrent withLinkHints(Torrent parsed) {
            List<List<String>> tiers = new ArrayList<>(parsed.announceList());
            if (tiers.isEmpty() && parsed.announce() != null) {
                tiers.add(List.of(parsed.announce()));
            }
            Set<String> known = new LinkedHashSet<>();
            tiers.forEach(known::addAll);
            for (URI tracker : trackers) {
                if (known.add(tracker.toString())) {
                    tiers.add(List.of(tracker.toString()));
                }
            }
            String announce = parsed.announce() != null ? parsed.announce()
                    : tiers.isEmpty() ? null : tiers.get(0).get(0);
            Set<String> webSeeds = new LinkedHashSet<>(parsed.webSeeds());
            webSeeds.addAll(link.webSeeds());
            return new Torrent(announce, tiers, parsed.creationDate(), parsed.comment(), parsed.createdBy(),
                    parsed.infoHash(), parsed.info(), parsed.infoDictionary(), List.copyOf(webSeeds));
        }

        /** Ends the search: stops what is still running and closes the connections still open. */
        @Override
        public void close() {
            done.cancel(false);
            pool.shutdownNow();
            for (PeerConnection connection : active) {
                closeQuietly(connection);
            }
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

    private static void closeQuietly(PeerConnection connection) {
        try {
            connection.close();
        } catch (IOException ignored) {
            // The attempt is being abandoned, so a failure to close does not matter.
        }
    }
}
