package com.vikasdubey.torrential.tracker;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/** Picks trackers out of a torrent's or magnet link's URLs, and announces through them. */
public final class TrackerUrls {

    private static final Logger LOG = Logger.getLogger(TrackerUrls.class.getName());

    private TrackerUrls() {}

    /**
     * The HTTP, HTTPS, and UDP URLs among {@code urls}, in order, without duplicates. Anything
     * else, including malformed URLs, is left out.
     */
    public static List<URI> supported(Collection<String> urls) {
        List<URI> result = new ArrayList<>();
        for (String url : urls) {
            try {
                URI uri = URI.create(url);
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                boolean ok = scheme.equals("http") || scheme.equals("https")
                        || (scheme.equals("udp") && uri.getPort() >= 0);
                if (ok && !result.contains(uri)) {
                    result.add(uri);
                }
            } catch (IllegalArgumentException malformed) {
                LOG.fine("skipping malformed tracker URL: " + url);
                // Skipped, the same as a tracker that cannot be reached.
            }
        }
        return result;
    }

    /**
     * Announces to every tracker at once, and returns the first answer. A dead or slow tracker
     * does not hold up the others. The requests still in flight finish in the background.
     *
     * @throws IOException if no tracker answered, or the list is empty
     */
    public static AnnounceResponse announce(List<URI> trackers, AnnounceRequest request) throws IOException {
        return announce(trackers, request, state -> { });
    }

    /**
     * Like {@link #announce(List, AnnounceRequest)}, and tells {@code outcome} how each tracker that
     * finished did. A request cancelled because another tracker answered first is not reported.
     */
    public static AnnounceResponse announce(List<URI> trackers, AnnounceRequest request,
            Consumer<TrackerState> outcome) throws IOException {
        if (trackers.isEmpty()) {
            throw new IOException("no HTTP, HTTPS, or UDP tracker to announce to");
        }
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletionService<AnnounceResponse> answers = new ExecutorCompletionService<>(pool);
            for (URI tracker : trackers) {
                answers.submit(() -> {
                    try {
                        AnnounceResponse response = clientFor(tracker).announce(request);
                        outcome.accept(new TrackerState(tracker.toString(), "Working",
                                response.seeders(), response.leechers()));
                        return response;
                    } catch (IOException e) {
                        if (!Thread.currentThread().isInterrupted()) {
                            outcome.accept(new TrackerState(tracker.toString(), "Failed: " + e.getMessage(), -1, -1));
                        }
                        LOG.fine("tracker " + tracker + " failed: " + e.getMessage());
                        throw e;
                    }
                });
            }
            IOException lastFailure = null;
            for (int i = 0; i < trackers.size(); i++) {
                try {
                    return answers.take().get();
                } catch (ExecutionException failed) {
                    if (failed.getCause() instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    lastFailure = new IOException(failed.getCause());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("interrupted while announcing");
                }
            }
            throw new IOException("no tracker answered: " + lastFailure.getMessage(), lastFailure);
        } finally {
            pool.shutdownNow();
        }
    }

    private static TrackerClient clientFor(URI tracker) {
        return tracker.getScheme().equalsIgnoreCase("udp")
                ? new UdpTrackerClient(tracker)
                : new HttpTrackerClient(tracker);
    }
}
