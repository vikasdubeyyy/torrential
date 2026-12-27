package com.vikasdubey.torrential.gui.service;

/** Coarse life-cycle state of one torrent, as the UI shows it. */
public enum TorrentState {
    QUEUED("Queued", true),
    METADATA("Fetching metadata", true),
    CHECKING("Checking", true),
    DOWNLOADING("Downloading", true),
    SEEDING("Seeding", true),
    PAUSED("Paused", false),
    ERROR("Error", false);

    private final String label;
    private final boolean active;

    TorrentState(String label, boolean active) {
        this.label = label;
        this.active = active;
    }

    public String label() {
        return label;
    }

    /** True when the torrent is running and so can be paused. */
    public boolean active() {
        return active;
    }
}
