package com.vikasdubey.torrential.engine;

import com.vikasdubey.torrential.peer.PeerInfo;
import com.vikasdubey.torrential.tracker.TrackerState;
import java.util.List;

/** A torrent's connections at one moment. Both lists are empty while it is not running. */
public record TorrentDetails(List<PeerInfo> peers, List<TrackerState> trackers) {

    public TorrentDetails {
        peers = List.copyOf(peers);
        trackers = List.copyOf(trackers);
    }
}
