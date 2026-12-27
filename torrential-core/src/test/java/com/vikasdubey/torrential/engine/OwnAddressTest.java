package com.vikasdubey.torrential.engine;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OwnAddressTest {

    private static final int PORT = 51413;

    private static InetSocketAddress at(String host, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(host), port);
    }

    @Test
    void loopbackOnOurPortIsUs() throws Exception {
        OwnAddress own = new OwnAddress(PORT, () -> null);

        assertTrue(own.isOurs(at("127.0.0.1", PORT)));
        assertTrue(own.isOurs(at("::1", PORT)));
        assertTrue(own.isOurs(at("0.0.0.0", PORT)));
    }

    @Test
    void anotherPortOnTheSameHostIsAnotherClient() throws Exception {
        OwnAddress own = new OwnAddress(PORT, () -> null);

        assertFalse(own.isOurs(at("127.0.0.1", PORT + 1)));
    }

    @Test
    void theExternalAddressOnOurPortIsUsOnceItIsKnown() throws Exception {
        InetAddress[] external = {null};
        OwnAddress own = new OwnAddress(PORT, () -> external[0]);
        assertFalse(own.isOurs(at("203.0.113.9", PORT)));

        external[0] = InetAddress.getByName("203.0.113.9");

        assertTrue(own.isOurs(at("203.0.113.9", PORT)));
        assertFalse(own.isOurs(at("203.0.113.9", PORT + 1)));
        assertFalse(own.isOurs(at("203.0.113.10", PORT)));
    }

    @Test
    void anAddressOfOneOfOurNetworkInterfacesIsUs() throws Exception {
        Optional<InetAddress> mine = Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                .flatMap(network -> Collections.list(network.getInetAddresses()).stream())
                .filter(address -> !address.isLoopbackAddress())
                .findFirst();
        org.junit.jupiter.api.Assumptions.assumeTrue(mine.isPresent(), "no network interface with an address");
        OwnAddress own = new OwnAddress(PORT, () -> null);

        assertTrue(own.isOurs(new InetSocketAddress(mine.get(), PORT)));
        assertFalse(own.isOurs(new InetSocketAddress(mine.get(), PORT + 1)));
    }

    @Test
    void anUnresolvedAddressIsNotUs() {
        OwnAddress own = new OwnAddress(PORT, () -> null);

        assertFalse(assertDoesNotThrow(() -> own.isOurs(InetSocketAddress.createUnresolved("no-such-host.invalid", PORT))));
    }
}
