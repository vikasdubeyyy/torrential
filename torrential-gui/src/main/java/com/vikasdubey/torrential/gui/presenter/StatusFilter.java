package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;
import java.util.function.Predicate;

/** The sidebar's status rows. Each one is a rule over a torrent's current status, so counts and the table agree. */
public enum StatusFilter {
    ALL("All", s -> true),
    DOWNLOADING("Downloading", s -> s.state() == TorrentState.DOWNLOADING),
    SEEDING("Seeding", s -> s.state() == TorrentState.SEEDING),
    COMPLETED("Completed", s -> s.progress() >= 1),
    RUNNING("Running", s -> s.state().active()),
    PAUSED("Paused", s -> s.state() == TorrentState.PAUSED),
    ACTIVE("Active", s -> s.downRate() > 0 || s.upRate() > 0),
    INACTIVE("Inactive", s -> s.downRate() <= 0 && s.upRate() <= 0),
    /** Wants to download but nothing is arriving. */
    STALLED("Stalled", s -> s.state() == TorrentState.DOWNLOADING && s.downRate() <= 0),
    CHECKING("Checking", s -> s.state() == TorrentState.CHECKING),
    ERRORED("Errored", s -> s.state() == TorrentState.ERROR);

    private final String label;
    private final Predicate<TorrentStatus> rule;

    StatusFilter(String label, Predicate<TorrentStatus> rule) {
        this.label = label;
        this.rule = rule;
    }

    public String label() {
        return label;
    }

    public boolean matches(TorrentStatus status) {
        return rule.test(status);
    }
}
