package com.vikasdubey.torrential.dht;

import com.vikasdubey.torrential.bencode.BDict;
import com.vikasdubey.torrential.bencode.BInteger;
import com.vikasdubey.torrential.bencode.BList;
import com.vikasdubey.torrential.bencode.BString;
import com.vikasdubey.torrential.bencode.BValue;
import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.tracker.CompactPeers;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;

/**
 * A node in the BitTorrent DHT (BEP 5). It answers queries from other nodes, runs iterative
 * lookups to find peers for a torrent, and announces itself as a peer for torrents it serves.
 *
 * <p>The socket is UDP, so one receive loop reads every reply. Each outgoing query waits on a
 * future keyed by its transaction ID and sender address, which is what stops a stray reply from
 * completing the wrong query.
 *
 * <p>Maintenance runs on a schedule. It pings every known node, refreshes the table with a lookup
 * toward a random ID, expires announced peers that have gone quiet, and rejoins through the
 * seeds if the table has emptied. Nodes that stop answering are removed by the routing table.
 */
public final class DhtNode implements AutoCloseable {

    /** Timing and retention, which tests shorten. The defaults follow the usual client practice. */
    public record Settings(Duration queryTimeout, Duration maintenanceInterval, Duration peerLifetime) {

        public static Settings defaults() {
            return new Settings(Duration.ofSeconds(3), Duration.ofMinutes(15), Duration.ofMinutes(30));
        }
    }

    /** Nodes per lookup round, and the size of the neighbourhood a lookup tries to reach (BEP 5's k). */
    static final int BUCKET_SIZE = 8;
    static final int ALPHA = 8;
    static final int MAX_ROUNDS = 10;
    static final int MAX_PEERS = 50;
    static final int MAX_STORED_PEERS = 200;
    /** Buckets refreshed per maintenance pass, so a pass takes a bounded number of lookups. */
    static final int MAX_REFRESHES_PER_PASS = 8;
    /** How many different nodes must report the same address before we believe it is ours. */
    static final int EXTERNAL_ADDRESS_VOTES = 3;
    /** Candidate addresses kept while voting. A hostile node cannot grow the tally past this. */
    private static final int MAX_CANDIDATE_ADDRESSES = 32;
    private static final Duration SECRET_LIFETIME = Duration.ofMinutes(5);

    private static final int ERROR_PROTOCOL = 203;
    private static final int ERROR_METHOD_UNKNOWN = 204;
    private static final Logger LOG = Logger.getLogger(DhtNode.class.getName());

    private final DatagramSocket socket;
    private final Settings settings;
    /** Replaced when we learn an external address that our ID does not fit (BEP 42). */
    private volatile NodeId id = NodeId.random();
    private volatile RoutingTable table = new RoutingTable(id, BUCKET_SIZE);
    /** For each address nodes say they see us at, the distinct nodes that said so. */
    private final Map<InetAddress, Set<InetAddress>> addressVotes = new HashMap<>();
    private volatile InetAddress externalAddress;
    private final Map<String, CompletableFuture<Message>> pending = new ConcurrentHashMap<>();
    /** Nodes being pinged before a replacement. Keeps to one ping per node at a time. */
    private final Set<InetSocketAddress> confirming = ConcurrentHashMap.newKeySet();
    /** For each torrent, the peers that announced it, with the time of each announcement. */
    private final Map<Sha1Hash, Map<InetSocketAddress, Long>> announced = new ConcurrentHashMap<>();
    private final Random random = new Random();
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor();
    private volatile List<InetSocketAddress> seeds = List.of();
    private byte[] secret = newSecret();
    private byte[] previousSecret = secret;
    private long secretMillis = System.currentTimeMillis();

    /**
     * @param port the UDP port to listen on. Use 0 for any free port.
     */
    public DhtNode(int port) throws IOException {
        this(port, Settings.defaults());
    }

    public DhtNode(int port, Settings settings) throws IOException {
        this.socket = new DatagramSocket(port);
        this.settings = settings;
    }

    /**
     * What happened when we tried one bootstrap seed.
     *
     * @param seed the seed, as given; unresolved if its hostname did not resolve
     * @param resolved whether its hostname resolved to an address
     * @param answered whether it replied to our find_node query
     * @param nodesLearned how many nodes its reply added to our routing table
     */
    public record SeedResult(InetSocketAddress seed, boolean resolved, boolean answered, int nodesLearned) {}

    /**
     * The well-known public bootstrap nodes. Addresses are resolved when this is called. A name
     * that does not resolve is kept, so a bootstrap report can say so.
     */
    public static List<InetSocketAddress> defaultBootstrapNodes() {
        List<InetSocketAddress> seeds = new ArrayList<>();
        // Chosen by a live check. The other well-known seeds did not answer in repeated runs.
        seeds.add(new InetSocketAddress("dht.transmissionbt.com", 6881));
        seeds.add(new InetSocketAddress("dht.libtorrent.org", 25401));
        return seeds;
    }

    /** Starts answering queries, delivering replies, and running maintenance. Returns at once. */
    public void start() {
        Thread.ofVirtual().start(this::receiveLoop);
        long interval = settings.maintenanceInterval().toMillis();
        maintenance.scheduleAtFixedRate(() -> {
            try {
                maintain();
            } catch (IOException | RuntimeException failedPass) {
                LOG.fine("maintenance pass failed: " + failedPass);
                // A failed maintenance pass must not stop the next one. The table repairs itself over time.
            }
        }, interval, interval, TimeUnit.MILLISECONDS);
    }

    public NodeId id() {
        return id;
    }

    /**
     * Our address as other nodes see it, once enough of them agree on it. Empty until then, and
     * always empty on a local network, where there is no outside view to learn.
     */
    public Optional<InetAddress> externalAddress() {
        return Optional.ofNullable(externalAddress);
    }

    public int port() {
        return socket.getLocalPort();
    }

    /** How many nodes the routing table holds. */
    public int routingTableSize() {
        return table.size();
    }

    @Override
    public void close() {
        maintenance.shutdownNow();
        socket.close();
    }

    /**
     * Introduces this node to the DHT. It asks each seed for nodes near our own ID, and then looks
     * up our own ID so the routing table fills with nodes close to us. The seeds are remembered,
     * so maintenance can rejoin through them later.
     *
     * @return one result per seed, in the order given, so a caller can see which seeds helped
     */
    public List<SeedResult> bootstrap(List<InetSocketAddress> seedAddresses) throws IOException {
        seeds = List.copyOf(seedAddresses);
        List<SeedResult> results = new ArrayList<>();
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<Optional<Message>>> replies = new ArrayList<>();
            for (InetSocketAddress seed : seedAddresses) {
                replies.add(seed.isUnresolved() ? null : pool.submit(() -> query(findNode(id), seed)));
            }
            for (int i = 0; i < seedAddresses.size(); i++) {
                InetSocketAddress seed = seedAddresses.get(i);
                if (replies.get(i) == null) {
                    results.add(new SeedResult(seed, false, false, 0));
                    continue;
                }
                int learned = awaitAndRecord(replies.get(i), seed);
                results.add(new SeedResult(seed, true, learned >= 0, Math.max(learned, 0)));
            }
        } finally {
            pool.close();
        }
        lookup(id, false);
        return results;
    }

    /**
     * One maintenance pass. Pings every known node, so replies refresh them and silence counts
     * against them. Looks up a random ID to refresh the parts of the table that have gone stale.
     * Expires announced peers that have not been refreshed. Rejoins through the seeds if the table
     * is empty. Runs on a schedule, and may also be called directly.
     */
    public void maintain() throws IOException {
        List<Node> nodes = table.all();
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            for (Node node : nodes) {
                pool.submit(() -> query(ping(), node.address()));
            }
        } finally {
            pool.close();
        }

        // Refresh a sample of the buckets. A lookup inside a bucket fills it with live nodes.
        List<NodeId> targets = new ArrayList<>(table.refreshTargets());
        Collections.shuffle(targets, random);
        for (NodeId target : targets.subList(0, Math.min(MAX_REFRESHES_PER_PASS, targets.size()))) {
            lookup(target, false);
        }
        expireAnnouncedPeers();

        if (table.size() == 0 && !seeds.isEmpty()) {
            bootstrap(seeds);
        }
    }

    /** Peers that have announced this torrent, found by an iterative get_peers lookup. */
    public List<InetSocketAddress> findPeers(Sha1Hash infoHash) {
        return List.copyOf(lookup(new NodeId(infoHash.bytes()), true).peers());
    }

    /**
     * Announces that this node serves {@code infoHash} on {@code port}, to the nodes closest to the
     * torrent that gave us a write token. Returns how many nodes accepted the announcement.
     */
    public int announce(Sha1Hash infoHash, int port) {
        LookupResult result = lookup(new NodeId(infoHash.bytes()), true);
        int accepted = 0;
        for (InetSocketAddress holder : result.holders()) {
            BDict args = withSender(new BDict(Map.of(
                    "info_hash", new BString(infoHash.bytes()),
                    "port", new BInteger(port),
                    "token", new BString(result.tokens().get(holder)))));
            Optional<Message> reply = query(Message.query(newTransactionId(), "announce_peer", args), holder);
            if (reply.isPresent()) {
                accepted++;
            }
        }
        return accepted;
    }

    private void receiveLoop() {
        byte[] buffer = new byte[4096];
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (IOException closed) {
                return;
            }
            Optional<Message> message = Message.decode(Arrays.copyOf(packet.getData(), packet.getLength()));
            if (message.isEmpty()) {
                continue;
            }
            InetSocketAddress from = (InetSocketAddress) packet.getSocketAddress();
            if (message.get().kind() == Message.Kind.QUERY) {
                try {
                    send(withObservedAddress(answer(message.get(), from), from), from);
                } catch (IOException unsendable) {
                    // A reply that cannot be sent is dropped. The querier will time out.
                }
            } else {
                CompletableFuture<Message> waiting = pending.remove(key(message.get().transactionId(), from));
                if (waiting != null) {
                    waiting.complete(message.get());
                }
            }
        }
    }

    /** Tells the querier which address its query came from, as BEP 42 asks of every response. */
    private static Message withObservedAddress(Message reply, InetSocketAddress from) {
        return reply.kind() == Message.Kind.RESPONSE ? reply.withObservedAddress(encodePeer(from)) : reply;
    }

    /** Builds the reply to a query, and remembers the sender as a node we can reach. */
    private Message answer(Message query, InetSocketAddress from) {
        BDict args = query.body();
        NodeId sender = senderId(args);
        if (sender == null) {
            return Message.error(query.transactionId(), ERROR_PROTOCOL, "missing or invalid node ID");
        }
        learn(new Node(sender, from));

        return switch (query.method()) {
            case "ping" -> Message.response(query.transactionId(), withSender(new BDict(Map.of())));
            case "find_node" -> {
                NodeId target = nodeIdAt(args, "target");
                if (target == null) {
                    yield Message.error(query.transactionId(), ERROR_PROTOCOL, "missing target");
                }
                yield Message.response(query.transactionId(), withSender(new BDict(nodeEntries(target))));
            }
            case "get_peers" -> {
                Sha1Hash infoHash = hashAt(args, "info_hash");
                if (infoHash == null) {
                    yield Message.error(query.transactionId(), ERROR_PROTOCOL, "missing info_hash");
                }
                BDict result = new BDict(Map.of("token", new BString(token(from.getAddress()))));
                Set<InetSocketAddress> peers = announced.getOrDefault(infoHash, Map.of()).keySet();
                if (peers.isEmpty()) {
                    result = withNodes(result, new NodeId(infoHash.bytes()));
                } else {
                    result = withValues(result, peers);
                }
                yield Message.response(query.transactionId(), withSender(result));
            }
            case "announce_peer" -> {
                Sha1Hash infoHash = hashAt(args, "info_hash");
                BValue port = args.entries().get("port");
                BValue token = args.entries().get("token");
                if (infoHash == null || !(port instanceof BInteger portNumber)
                        || !(token instanceof BString tokenBytes) || !tokenValid(tokenBytes.bytes(), from.getAddress())) {
                    yield Message.error(query.transactionId(), ERROR_PROTOCOL, "bad token");
                }
                remember(infoHash, new InetSocketAddress(from.getAddress(), (int) portNumber.value()));
                yield Message.response(query.transactionId(), withSender(new BDict(Map.of())));
            }
            default -> Message.error(query.transactionId(), ERROR_METHOD_UNKNOWN, "method unknown");
        };
    }

    private BDict withNodes(BDict result, NodeId target) {
        Map<String, BValue> entries = new HashMap<>(result.entries());
        entries.putAll(nodeEntries(target));
        return new BDict(entries);
    }

    /**
     * The closest known nodes to {@code target}, split by address family: {@code nodes} for IPv4
     * and {@code nodes6} for IPv6 (BEP 32). Each family contributes up to {@link #BUCKET_SIZE}.
     */
    private Map<String, BValue> nodeEntries(NodeId target) {
        List<Node> closest = table.closest(target, Integer.MAX_VALUE);
        List<Node> ipv4 = closest.stream().filter(n -> n.address().getAddress() instanceof Inet4Address)
                .limit(BUCKET_SIZE).toList();
        List<Node> ipv6 = closest.stream().filter(n -> n.address().getAddress() instanceof Inet6Address)
                .limit(BUCKET_SIZE).toList();
        return Map.of(
                "nodes", new BString(Node.encodeCompact(ipv4)),
                "nodes6", new BString(Node.encodeCompact6(ipv6)));
    }

    /** Adds the stored peers as {@code values} (IPv4) and {@code values6} (IPv6) to a get_peers reply. */
    private static BDict withValues(BDict result, Set<InetSocketAddress> peers) {
        List<BValue> ipv4 = new ArrayList<>();
        List<BValue> ipv6 = new ArrayList<>();
        for (InetSocketAddress peer : peers) {
            (peer.getAddress() instanceof Inet6Address ? ipv6 : ipv4).add(new BString(encodePeer(peer)));
        }
        Map<String, BValue> entries = new HashMap<>(result.entries());
        if (!ipv4.isEmpty()) {
            entries.put("values", new BList(ipv4));
        }
        if (!ipv6.isEmpty()) {
            entries.put("values6", new BList(ipv6));
        }
        return new BDict(entries);
    }

    private void remember(Sha1Hash infoHash, InetSocketAddress peer) {
        Map<InetSocketAddress, Long> peers = announced.computeIfAbsent(infoHash, h -> new ConcurrentHashMap<>());
        if (peers.size() < MAX_STORED_PEERS || peers.containsKey(peer)) {
            peers.put(peer, System.currentTimeMillis());
        }
    }

    /** Drops announcements older than the peer lifetime, and torrents left with none. */
    private void expireAnnouncedPeers() {
        long cutoff = System.currentTimeMillis() - settings.peerLifetime().toMillis();
        for (Map<InetSocketAddress, Long> peers : announced.values()) {
            peers.values().removeIf(announcedAt -> announcedAt < cutoff);
        }
        announced.values().removeIf(Map::isEmpty);
    }

    /**
     * Offers a node to the routing table. It must pass the BEP 42 check for its address. If its
     * bucket is full, the least recently seen node is pinged on a thread of its own. Only a node that
     * fails to answer gives way, so a live node is never replaced by a newcomer.
     */
    private void learn(Node node) {
        if (!NodeIdSecurity.isValid(node.id(), node.address().getAddress())) {
            return;
        }
        if (table.add(node)) {
            return;
        }
        Node stale = table.leastRecentlySeenFor(node);
        if (stale != null && confirming.add(stale.address())) {
            Thread.ofVirtual().start(() -> {
                try {
                    if (query(ping(), stale.address()).isEmpty()) {
                        table.replaceIfStale(stale, node);
                    }
                } finally {
                    confirming.remove(stale.address());
                }
            });
        }
    }

    /** Sends a query and waits for its reply. Returns empty on timeout, an error reply, or a send failure. */
    private Optional<Message> query(Message query, InetSocketAddress to) {
        String key = key(query.transactionId(), to);
        CompletableFuture<Message> reply = new CompletableFuture<>();
        pending.put(key, reply);
        try {
            send(query, to);
            Message response = reply.get(settings.queryTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (response.kind() != Message.Kind.RESPONSE) {
                return Optional.empty();
            }
            NodeId responder = senderId(response.body());
            if (responder != null) {
                learn(new Node(responder, to));
            }
            observe(response, to.getAddress());
            return Optional.of(response);
        } catch (TimeoutException silent) {
            table.recordFailure(to);
            return Optional.empty();
        } catch (ExecutionException | IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            pending.remove(key);
        }
    }

    /**
     * Counts a replier's report of our address. Once {@link #EXTERNAL_ADDRESS_VOTES} different
     * nodes agree on an address, it becomes our external address, and our node ID is replaced if it
     * does not fit that address (BEP 42).
     */
    private void observe(Message response, InetAddress replier) {
        byte[] compact = response.observedAddress();
        if (compact == null) {
            return;
        }
        List<InetSocketAddress> reported = CompactPeers.parse(compact, compact.length - 2);
        if (reported.size() == 1) {
            observeAddress(reported.get(0).getAddress(), replier);
        }
    }

    /** One node's vote for our external address. Addresses BEP 42 does not cover are not votes. */
    void observeAddress(InetAddress reported, InetAddress replier) {
        if (!NodeIdSecurity.applies(reported)) {
            return;
        }
        synchronized (addressVotes) {
            if (addressVotes.size() >= MAX_CANDIDATE_ADDRESSES && !addressVotes.containsKey(reported)) {
                addressVotes.clear();
            }
            Set<InetAddress> voters = addressVotes.computeIfAbsent(reported, a -> new HashSet<>());
            voters.add(replier);
            if (voters.size() < EXTERNAL_ADDRESS_VOTES || reported.equals(externalAddress)) {
                return;
            }
            externalAddress = reported;
            if (!NodeIdSecurity.isValid(id, reported)) {
                useNodeId(NodeIdSecurity.generateFor(reported));
            }
        }
    }

    /** Switches to a new node ID. The routing table is built again around it, from the nodes we already know. */
    private void useNodeId(NodeId replacement) {
        RoutingTable old = table;
        RoutingTable fresh = new RoutingTable(replacement, BUCKET_SIZE);
        for (Node node : old.all()) {
            fresh.add(node);
        }
        LOG.info("node ID " + id + " does not fit our external address " + externalAddress + "; now " + replacement);
        id = replacement;
        table = fresh;
    }

    private void send(Message message, InetSocketAddress to) throws IOException {
        byte[] bytes = message.encode();
        socket.send(new DatagramPacket(bytes, bytes.length, to));
    }

    /**
     * Records a seed's reply. Returns the number of nodes it named, or -1 if it did not answer.
     */
    private int awaitAndRecord(Future<Optional<Message>> reply, InetSocketAddress seed) throws IOException {
        try {
            Optional<Message> response = reply.get();
            if (response.isEmpty()) {
                return -1;
            }
            Message message = response.get();
            NodeId responder = senderId(message.body());
            if (responder != null) {
                learn(new Node(responder, seed));
            }
            List<Node> named = new ArrayList<>(Node.decodeCompact(bytesOr(message.body(), "nodes")));
            named.addAll(Node.decodeCompact6(bytesOr(message.body(), "nodes6")));
            named.forEach(table::add);
            return named.size();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("bootstrap interrupted", e);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        }
    }

    /** The result of one lookup: the peers found, and the nodes that gave us write tokens. */
    private record LookupResult(Set<InetSocketAddress> peers, List<InetSocketAddress> holders,
            Map<InetSocketAddress, byte[]> tokens) {}

    /**
     * An iterative lookup toward {@code target}. Each round asks the {@link #ALPHA} closest nodes
     * we have not asked yet, and adds whatever nodes they name to the candidates. It stops when
     * there is nobody left to ask, when enough peers have been found, or after {@link #MAX_ROUNDS}.
     */
    private LookupResult lookup(NodeId target, boolean wantPeers) {
        Map<InetSocketAddress, Node> known = new HashMap<>();
        for (Node node : table.closest(target, BUCKET_SIZE * 2)) {
            known.put(node.address(), node);
        }
        Set<InetSocketAddress> asked = new HashSet<>();
        Set<InetSocketAddress> peers = new LinkedHashSet<>();
        Map<InetSocketAddress, byte[]> tokens = new HashMap<>();

        for (int round = 0; round < MAX_ROUNDS && peers.size() < MAX_PEERS; round++) {
            List<Node> batch = known.values().stream()
                    .filter(node -> !asked.contains(node.address()))
                    .sorted((a, b) -> NodeId.compareDistance(a.id(), b.id(), target))
                    .limit(ALPHA)
                    .toList();
            if (batch.isEmpty()) {
                break;
            }
            asked.addAll(batch.stream().map(Node::address).toList());

            List<Optional<Message>> replies = askAll(batch, target, wantPeers);
            for (int i = 0; i < batch.size(); i++) {
                Optional<Message> reply = replies.get(i);
                if (reply.isEmpty()) {
                    continue;
                }
                BDict body = reply.get().body();
                InetSocketAddress address = batch.get(i).address();
                if (body.entries().get("token") instanceof BString token) {
                    tokens.put(address, token.bytes());
                }
                if (wantPeers) {
                    peers.addAll(peersIn(body, "values", CompactPeers.IPV4_ADDRESS_LENGTH));
                    peers.addAll(peersIn(body, "values6", CompactPeers.IPV6_ADDRESS_LENGTH));
                }
                for (Node node : Node.decodeCompact(bytesOr(body, "nodes"))) {
                    known.putIfAbsent(node.address(), node);
                }
                for (Node node : Node.decodeCompact6(bytesOr(body, "nodes6"))) {
                    known.putIfAbsent(node.address(), node);
                }
            }
        }

        List<InetSocketAddress> holders = tokens.keySet().stream()
                .map(address -> known.getOrDefault(address, new Node(id, address)))
                .sorted((a, b) -> NodeId.compareDistance(a.id(), b.id(), target))
                .limit(BUCKET_SIZE)
                .map(Node::address)
                .toList();
        return new LookupResult(peers, holders, tokens);
    }

    /** Sends one round of queries in parallel, and waits for all of them. */
    private List<Optional<Message>> askAll(List<Node> batch, NodeId target, boolean wantPeers) {
        List<Future<Optional<Message>>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Node node : batch) {
                Message request = wantPeers
                        ? Message.query(newTransactionId(), "get_peers", withSender(new BDict(Map.of(
                                "info_hash", new BString(target.bytes())))))
                        : findNode(target);
                futures.add(pool.submit(() -> query(request, node.address())));
            }
        }
        List<Optional<Message>> replies = new ArrayList<>();
        for (Future<Optional<Message>> future : futures) {
            try {
                replies.add(future.get());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                replies.add(Optional.empty());
            } catch (ExecutionException e) {
                replies.add(Optional.empty());
            }
        }
        return replies;
    }

    private Message findNode(NodeId target) {
        return Message.query(newTransactionId(), "find_node", withSender(new BDict(Map.of(
                "target", new BString(target.bytes())))));
    }

    private Message ping() {
        return Message.query(newTransactionId(), "ping", withSender(new BDict(Map.of())));
    }

    /** Adds our own ID to a query's arguments, as every query must carry it. */
    private BDict withSender(BDict args) {
        Map<String, BValue> entries = new HashMap<>(args.entries());
        entries.put("id", new BString(id.bytes()));
        return new BDict(entries);
    }

    private byte[] newTransactionId() {
        byte[] transactionId = new byte[2];
        random.nextBytes(transactionId);
        return transactionId;
    }

    /**
     * Identifies an outstanding query. The IP and port are used rather than the address's string
     * form, because a seed given by hostname prints differently from the literal address that replies arrive from.
     */
    private static String key(byte[] transactionId, InetSocketAddress address) {
        return Arrays.toString(transactionId) + "@" + address.getAddress().getHostAddress() + ":" + address.getPort();
    }

    private static NodeId senderId(BDict args) {
        return args == null ? null : nodeIdAt(args, "id");
    }

    private static NodeId nodeIdAt(BDict dict, String key) {
        return dict.entries().get(key) instanceof BString bytes && bytes.bytes().length == NodeId.LENGTH
                ? new NodeId(bytes.bytes())
                : null;
    }

    private static Sha1Hash hashAt(BDict dict, String key) {
        return dict.entries().get(key) instanceof BString bytes && bytes.bytes().length == Sha1Hash.LENGTH
                ? new Sha1Hash(bytes.bytes())
                : null;
    }

    private static byte[] bytesOr(BDict dict, String key) {
        return dict.entries().get(key) instanceof BString bytes ? bytes.bytes() : new byte[0];
    }

    /** A peer in compact form: 6 bytes for IPv4, 18 for IPv6, each followed by a big-endian port. */
    private static byte[] encodePeer(InetSocketAddress peer) {
        byte[] address = peer.getAddress().getAddress();
        byte[] out = new byte[address.length + 2];
        System.arraycopy(address, 0, out, 0, address.length);
        out[address.length] = (byte) (peer.getPort() >> 8);
        out[address.length + 1] = (byte) peer.getPort();
        return out;
    }

    /** The peers in one compact list key of a reply, read at the given address length. */
    private static List<InetSocketAddress> peersIn(BDict body, String key, int addressLength) {
        List<InetSocketAddress> peers = new ArrayList<>();
        if (body.entries().get(key) instanceof BList values) {
            for (BValue value : values.items()) {
                if (value instanceof BString compact) {
                    peers.addAll(CompactPeers.parse(compact.bytes(), addressLength));
                }
            }
        }
        return peers;
    }

    private byte[] newSecret() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return bytes;
    }

    /** Rotates the token secret once it is older than {@link #SECRET_LIFETIME}, keeping the last one valid too. */
    private synchronized void rotateSecretIfDue() {
        if (System.currentTimeMillis() - secretMillis > SECRET_LIFETIME.toMillis()) {
            previousSecret = secret;
            secret = newSecret();
            secretMillis = System.currentTimeMillis();
        }
    }

    /** A write token for an address, which only that address can use for a short while. */
    private synchronized byte[] token(InetAddress address) {
        rotateSecretIfDue();
        return tokenFor(secret, address);
    }

    private synchronized boolean tokenValid(byte[] token, InetAddress address) {
        rotateSecretIfDue();
        return Arrays.equals(token, tokenFor(secret, address)) || Arrays.equals(token, tokenFor(previousSecret, address));
    }

    private static byte[] tokenFor(byte[] secret, InetAddress address) {
        byte[] input = ByteBuffer.allocate(secret.length + address.getAddress().length)
                .put(secret).put(address.getAddress()).array();
        return Arrays.copyOf(Sha1Hash.of(input).bytes(), 8);
    }
}
