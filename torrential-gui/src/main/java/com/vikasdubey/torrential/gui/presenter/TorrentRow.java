package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;

/**
 * One table row, already formatted for display. The raw numbers at the end are what a column sorts by, so
 * "850.0 MiB" sorts after "3.0 GiB" by size, not by its text. {@code etaKey} is the seconds left, or
 * {@link Long#MAX_VALUE} when no ETA is shown, so rows without one sort last.
 */
public record TorrentRow(String id, String name, String size, double progress, String progressText,
                         TorrentState state, String stateText, String downSpeed, String upSpeed,
                         String peers, String eta, long totalBytes, long downRate, long upRate,
                         int peerCount, int seedCount, long etaKey) {

    public static TorrentRow of(TorrentStatus s) {
        String stateText = s.state() == TorrentState.ERROR && s.errorMessage() != null
                ? "Error: " + s.errorMessage() : s.state().label();
        boolean done = s.progress() >= 1;
        String eta = done || s.state() != TorrentState.DOWNLOADING ? "" : Formatters.eta(s.etaSeconds());
        long etaKey = eta.isEmpty() || s.etaSeconds() < 0 ? Long.MAX_VALUE : s.etaSeconds();
        return new TorrentRow(s.id(), s.name(), Formatters.bytes(s.totalBytes()), s.progress(),
                Formatters.percent(s.progress()), s.state(), stateText,
                Formatters.rate(s.downRate()), Formatters.rate(s.upRate()),
                s.peers() + " (" + s.seeds() + " seeds)",
                eta, s.totalBytes(), s.downRate(), s.upRate(), s.peers(), s.seeds(), etaKey);
    }
}
