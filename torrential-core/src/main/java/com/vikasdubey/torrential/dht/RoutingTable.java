package com.vikasdubey.torrential.dht;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The nodes this DHT node knows about, in Kademlia buckets (BEP 5).
 *
 * <p>Each bucket covers the node IDs that share a prefix of some length, and holds up to
 * {@code bucketSize} nodes. The buckets together cover the whole ID space. Only the bucket that
 * holds our own ID may split. Splitting keeps the nodes closest to us in fine-grained buckets,
 * while distant regions stay coarse. A full bucket elsewhere refuses new nodes, so the table
 * stays stable.
 *
 * <p>A node that fails to answer {@link #MAX_FAILURES} times in a row is removed, so the table
 * drops nodes that have gone offline and makes room for live ones.
 */
final class RoutingTable {

    /** Consecutive timeouts after which a node is removed. */
    static final int MAX_FAILURES = 2;

    /** No bucket is split deeper than this. It is far beyond what any real network needs. */
    static final int MAX_DEPTH = 64;

    private static final class Bucket {
        final int depth;
        final NodeId prefix;
        final List<Node> nodes = new ArrayList<>();

        Bucket(int depth, NodeId prefix) {
            this.depth = depth;
            this.prefix = prefix;
        }

        boolean covers(NodeId id) {
            return NodeId.sharePrefix(prefix, id, depth);
        }
    }

    private final NodeId self;
    private final int bucketSize;
    private final List<Bucket> buckets = new ArrayList<>();
    private final Map<InetSocketAddress, Integer> failures = new HashMap<>();

    RoutingTable(NodeId self, int bucketSize) {
        this.self = self;
        this.bucketSize = bucketSize;
        this.buckets.add(new Bucket(0, self));
    }

    /**
     * Adds a node, or refreshes it if its address is already known. A node that answers has
     * proved it is alive, so its failure count is cleared. Returns false if the node was not added,
     * which happens only when its bucket is full and cannot split.
     */
    synchronized boolean add(Node node) {
        if (node.id().equals(self)) {
            return false;
        }
        failures.remove(node.address());
        removeAddress(node.address());
        while (true) {
            Bucket bucket = bucketFor(node.id());
            if (bucket.nodes.size() < bucketSize) {
                bucket.nodes.add(node);
                return true;
            }
            if (!bucket.covers(self) || bucket.depth >= MAX_DEPTH) {
                return false;
            }
            split(bucket);
        }
    }

    /** Counts a timeout against a node, and removes it once it has failed {@link #MAX_FAILURES} times. */
    synchronized void recordFailure(InetSocketAddress address) {
        if (!containsAddress(address)) {
            return;
        }
        int count = failures.merge(address, 1, Integer::sum);
        if (count >= MAX_FAILURES) {
            removeAddress(address);
            failures.remove(address);
        }
    }

    /**
     * The node to ping before {@code candidate} can take a place in the table: the least recently
     * seen node in the candidate's bucket, but only when that bucket is full and cannot split. Null
     * otherwise, because the candidate fits, or it is our own ID, or its address is already known.
     */
    synchronized Node leastRecentlySeenFor(Node candidate) {
        if (candidate.id().equals(self) || containsAddress(candidate.address())) {
            return null;
        }
        Bucket bucket = bucketFor(candidate.id());
        boolean full = bucket.nodes.size() >= bucketSize;
        boolean splittable = bucket.covers(self) && bucket.depth < MAX_DEPTH;
        return full && !splittable ? bucket.nodes.get(0) : null;
    }

    /**
     * Replaces {@code stale} with {@code candidate}, but only if {@code stale} is still the node
     * {@link #leastRecentlySeenFor} would name. A node that answered our ping in the meantime has
     * moved to the back of its bucket, so it is kept. Returns true if the candidate was added.
     */
    synchronized boolean replaceIfStale(Node stale, Node candidate) {
        Bucket bucket = bucketFor(candidate.id());
        if (bucket.nodes.isEmpty() || !bucket.nodes.get(0).address().equals(stale.address())) {
            return false;
        }
        removeAddress(stale.address());
        failures.remove(stale.address());
        return add(candidate);
    }

    /** The up-to-{@code count} known nodes closest to {@code target}, nearest first. */
    synchronized List<Node> closest(NodeId target, int count) {
        List<Node> nodes = all();
        nodes.sort((a, b) -> NodeId.compareDistance(a.id(), b.id(), target));
        return nodes.subList(0, Math.min(count, nodes.size()));
    }

    /** Every known node, in no particular order. */
    synchronized List<Node> all() {
        List<Node> nodes = new ArrayList<>();
        for (Bucket bucket : buckets) {
            nodes.addAll(bucket.nodes);
        }
        return nodes;
    }

    /**
     * One random ID inside each bucket. Looking these up refreshes every part of the table, so
     * maintenance uses them as its refresh targets.
     */
    synchronized List<NodeId> refreshTargets() {
        List<NodeId> targets = new ArrayList<>();
        for (Bucket bucket : buckets) {
            targets.add(NodeId.randomWithinPrefix(bucket.prefix, bucket.depth));
        }
        return targets;
    }

    synchronized int size() {
        int total = 0;
        for (Bucket bucket : buckets) {
            total += bucket.nodes.size();
        }
        return total;
    }

    /** The one bucket whose prefix covers {@code id}. The buckets partition the ID space, so there is always one. */
    private Bucket bucketFor(NodeId id) {
        for (Bucket bucket : buckets) {
            if (bucket.covers(id)) {
                return bucket;
            }
        }
        throw new IllegalStateException("buckets do not cover the ID space");
    }

    /**
     * Splits a bucket in two, one level deeper. The child that holds our ID keeps the nodes near
     * us, and the other child takes the rest.
     */
    private void split(Bucket bucket) {
        int depth = bucket.depth + 1;
        Bucket ours = new Bucket(depth, self);
        Bucket theirs = new Bucket(depth, NodeId.flipBit(self, bucket.depth));
        for (Node node : bucket.nodes) {
            (ours.covers(node.id()) ? ours : theirs).nodes.add(node);
        }
        buckets.set(buckets.indexOf(bucket), ours);
        buckets.add(buckets.indexOf(ours) + 1, theirs);
    }

    private boolean containsAddress(InetSocketAddress address) {
        for (Bucket bucket : buckets) {
            for (Node node : bucket.nodes) {
                if (node.address().equals(address)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void removeAddress(InetSocketAddress address) {
        for (Bucket bucket : buckets) {
            bucket.nodes.removeIf(node -> node.address().equals(address));
        }
    }
}
