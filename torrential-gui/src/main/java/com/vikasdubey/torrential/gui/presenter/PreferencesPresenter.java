package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import com.vikasdubey.torrential.gui.service.EngineOptions;
import com.vikasdubey.torrential.gui.service.TorrentService;
import com.vikasdubey.torrential.gui.service.TorrentServiceException;

/**
 * The logic of the preferences window's engine-backed pages. The window passes what is in its fields as text and gets
 * back either an error to show or a note about what needs a restart. Folders go through {@link SettingsPresenter} and
 * speed limits through {@link LimitsPresenter}, so there is one place for each rule.
 */
public final class PreferencesPresenter {
    private static final int MAX_CONNECTIONS = 10_000;
    private static final int MAX_ACTIVE = 1_000;

    private final TorrentService service;
    private final SettingsPresenter folders;

    public PreferencesPresenter(TorrentService service, SettingsPresenter folders) {
        this.service = service;
        this.folders = folders;
    }

    public SettingsPresenter folders() {
        return folders;
    }

    public EngineOptions options() {
        return service.options();
    }

    public BandwidthLimits limits() {
        return service.limits();
    }

    /** What the user typed or ticked. Numbers are text so a bad entry can be reported instead of crashing. */
    public record Entries(String downloadFolder, String dataFolder, String downKiB, String upKiB, String port,
                          String connectionsPerTorrent, String activeDownloads, boolean seedAfterDownload,
                          boolean dht) { }

    /** An error to show (nothing was changed after it), or success with what needs a restart. */
    public record Outcome(String error, boolean restartNeeded) {
        public boolean ok() {
            return error == null;
        }
    }

    /**
     * Checks every entry first, then saves. Folders are saved first; if they are fine and a later step still fails,
     * the folders stay changed and the message says what failed.
     */
    public Outcome apply(Entries e) {
        EngineOptions before = service.options();
        EngineOptions wanted;
        try {
            wanted = new EngineOptions(
                    whole(e.port(), "Port", 0, 65535),
                    whole(e.connectionsPerTorrent(), "Connections per torrent", 1, MAX_CONNECTIONS),
                    whole(e.activeDownloads(), "Downloads at the same time", 0, MAX_ACTIVE),
                    e.seedAfterDownload(), e.dht());
        } catch (IllegalArgumentException ex) {
            return new Outcome(ex.getMessage(), false);
        }
        LimitsPresenter.Result limits = LimitsPresenter.parse(e.downKiB(), e.upKiB());
        if (!limits.ok()) {
            return new Outcome(limits.error(), false);
        }
        SettingsPresenter.Outcome folderOutcome = folders.apply(e.downloadFolder(), e.dataFolder());
        if (!folderOutcome.ok()) {
            return new Outcome(folderOutcome.error(), false);
        }
        try {
            service.setOptions(wanted);
            service.setLimits(limits.limits());
        } catch (TorrentServiceException ex) {
            return new Outcome(ex.getMessage(), false);
        }
        return new Outcome(null, folderOutcome.restartNeeded() || before.needsRestartFor(wanted));
    }

    /** A whole number in a range, or an error message naming the field. */
    private static int whole(String text, String label, int min, int max) {
        String t = text == null ? "" : text.trim();
        try {
            int v = Integer.parseInt(t);
            if (v < min || v > max) {
                throw new IllegalArgumentException(label + " must be between " + min + " and " + max);
            }
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " must be a whole number");
        }
    }
}
