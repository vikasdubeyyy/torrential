package com.vikasdubey.torrential.peer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bytes exchanged with each peer, keyed by the peer's ID from its handshake. The downloader
 * records what each peer sent us, and the seeder records what it sent each peer. Tit-for-tat reads
 * the received figures to decide who to upload to.
 *
 * <p>Keying by peer ID, not IP address, means two peers behind one NAT are counted separately, and
 * one peer that reconnects from another address keeps its history only if it keeps its ID.
 *
 * <p>Counts are halved on each {@link #decay}, so they describe recent behaviour rather than
 * everything since start-up.
 */
public final class PeerLedger {

    private static final class Counts {
        final AtomicLong received = new AtomicLong();
        final AtomicLong sent = new AtomicLong();
    }

    private final Map<PeerId, Counts> counts = new ConcurrentHashMap<>();

    public void receivedFrom(PeerId peer, long bytes) {
        counts.computeIfAbsent(peer, p -> new Counts()).received.addAndGet(bytes);
    }

    public void sentTo(PeerId peer, long bytes) {
        counts.computeIfAbsent(peer, p -> new Counts()).sent.addAndGet(bytes);
    }

    /** Recent bytes this peer sent us. Zero for a peer we have never heard from. */
    public long receivedFrom(PeerId peer) {
        Counts c = counts.get(peer);
        return c == null ? 0 : c.received.get();
    }

    /** Recent bytes we sent this peer. Zero for a peer we have never sent to. */
    public long sentTo(PeerId peer) {
        Counts c = counts.get(peer);
        return c == null ? 0 : c.sent.get();
    }

    /** Halves every count, so older activity fades out. Call once per choking round. */
    public void decay() {
        for (Counts c : counts.values()) {
            c.received.updateAndGet(v -> v / 2);
            c.sent.updateAndGet(v -> v / 2);
        }
    }
}
