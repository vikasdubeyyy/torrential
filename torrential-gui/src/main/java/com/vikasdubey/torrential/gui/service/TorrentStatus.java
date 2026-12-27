package com.vikasdubey.torrential.gui.service;

import java.util.Objects;

/**
 * Immutable snapshot of one torrent. Mirrors the status snapshot planned for the engine (M12).
 *
 * @param id       stable identifier, for example the hex info-hash
 * @param progress fraction of the wanted data that is verified, 0.0 to 1.0
 * @param downRate bytes per second, 0 when idle
 * @param upRate   bytes per second, 0 when idle
 * @param etaSeconds seconds until done, or -1 when unknown
 */
public record TorrentStatus(String id, String name, long totalBytes, double progress, TorrentState state,
                            long downRate, long upRate, int peers, int seeds, long etaSeconds,
                            String errorMessage) {
    public TorrentStatus {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(state, "state");
        if (progress < 0 || progress > 1) {
            throw new IllegalArgumentException("progress out of range: " + progress);
        }
    }
}
