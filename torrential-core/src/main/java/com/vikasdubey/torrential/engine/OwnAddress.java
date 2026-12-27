package com.vikasdubey.torrential.engine;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Tells whether a peer address is this client itself. Trackers and the DHT hand our own address
 * back to us once we announce, and connecting to it wastes a connection slot. Behind a NAT that
 * does not loop traffic back, the attempt only times out. The handshake also rejects a connection
 * to ourselves, but that comes after the connect.
 *
 * <p>An address is ours when it uses our listen port and its host is loopback, the wildcard, an
 * address of one of this machine's network interfaces, or our external address once it is known.
 * A different port on the same host is another client, so it is kept.
 */
final class OwnAddress {

    /** How long the interface addresses are reused before they are read again. */
    private static final Duration REFRESH = Duration.ofMinutes(1);

    private final int listenPort;
    private final Supplier<InetAddress> external;
    private Set<InetAddress> local = Set.of();
    private long localReadAt;
    private boolean localRead;

    /**
     * @param listenPort the port we accept peers on
     * @param external our address as the outside world sees it, or null while it is not known
     */
    OwnAddress(int listenPort, Supplier<InetAddress> external) {
        this.listenPort = listenPort;
        this.external = external;
    }

    boolean isOurs(InetSocketAddress peer) {
        InetAddress host = peer.getAddress();
        if (peer.getPort() != listenPort || host == null) {
            return false;
        }
        if (host.isLoopbackAddress() || host.isAnyLocalAddress() || host.equals(external.get())) {
            return true;
        }
        return interfaceAddresses().contains(host);
    }

    private synchronized Set<InetAddress> interfaceAddresses() {
        long now = System.nanoTime();
        if (!localRead || now - localReadAt > REFRESH.toNanos()) {
            Set<InetAddress> found = new HashSet<>();
            try {
                for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    found.addAll(Collections.list(network.getInetAddresses()));
                }
            } catch (SocketException unreadable) {
                // Without the list we only recognise loopback and the external address.
            }
            local = found;
            localRead = true;
            localReadAt = now;
        }
        return local;
    }
}
