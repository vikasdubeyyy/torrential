package com.vikasdubey.torrential.gui.service;

import java.util.List;

/** The detail pane's data for one torrent. {@code general} may be null when the service has nothing to add. */
public record TorrentDetails(List<FileStatus> files, List<PeerStatus> peers, List<TrackerStatus> trackers,
                             GeneralInfo general) {
    public TorrentDetails {
        files = List.copyOf(files);
        peers = List.copyOf(peers);
        trackers = List.copyOf(trackers);
    }

    public TorrentDetails(List<FileStatus> files, List<PeerStatus> peers, List<TrackerStatus> trackers) {
        this(files, peers, trackers, null);
    }
}
