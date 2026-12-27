package com.vikasdubey.torrential.tracker;

import java.net.InetSocketAddress;
import java.util.List;

/**
 * A tracker's answer to an announce.
 *
 * @param intervalSeconds how long to wait before the next periodic announce
 * @param peers peers the tracker suggested, which may be empty
 * @param seeders number of seeds the tracker knows about, or 0 if the tracker did not say
 * @param leechers number of leechers the tracker knows about, or 0 if the tracker did not say
 * @param warningMessage a non-fatal warning from the tracker, or {@code null}
 */
public record AnnounceResponse(
        int intervalSeconds,
        List<InetSocketAddress> peers,
        int seeders,
        int leechers,
        String warningMessage) {

    public AnnounceResponse {
        peers = List.copyOf(peers);
    }
}
