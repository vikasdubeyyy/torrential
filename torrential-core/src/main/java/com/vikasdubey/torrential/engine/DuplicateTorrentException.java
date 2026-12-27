package com.vikasdubey.torrential.engine;

/** Thrown when a torrent with the same info hash is already managed. */
public final class DuplicateTorrentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient TorrentStatus existing;

    public DuplicateTorrentException(TorrentStatus existing) {
        super("already added: " + existing.name() + " (" + existing.id() + ")");
        this.existing = existing;
    }

    /** The torrent that is already in the manager. */
    public TorrentStatus existing() {
        return existing;
    }
}
