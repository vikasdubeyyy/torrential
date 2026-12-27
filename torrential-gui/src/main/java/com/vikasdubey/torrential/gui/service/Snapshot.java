package com.vikasdubey.torrential.gui.service;

import java.util.List;

/** Everything the main window shows, delivered together so the table and status bar stay consistent. */
public record Snapshot(List<TorrentStatus> torrents, GlobalStatus global) {
    public Snapshot {
        torrents = List.copyOf(torrents);
    }
}
