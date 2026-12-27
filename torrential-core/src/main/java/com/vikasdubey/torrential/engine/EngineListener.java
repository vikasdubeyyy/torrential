package com.vikasdubey.torrential.engine;

/**
 * Receives changes from a {@link TorrentManager}. It has no UI types, so any front end can
 * implement it.
 *
 * <p>Calls come one at a time, in order, from a single engine thread that is never a UI thread: a
 * JavaFX or Swing front end must hop to its own thread. A slow listener delays later events but never
 * stalls downloads. Progress changes are batched, so a torrent that is moving produces about one
 * {@link #torrentUpdated} a second, not one per piece. A listener that throws is logged and skipped.
 */
public interface EngineListener {

    /** A torrent was added, or loaded at start-up. */
    default void torrentAdded(TorrentStatus status) { }

    /** A torrent's state, progress, speed, or peer count changed. */
    default void torrentUpdated(TorrentStatus status) { }

    /** A torrent was removed. {@code id} is its {@link TorrentStatus#id()}. */
    default void torrentRemoved(String id) { }
}
