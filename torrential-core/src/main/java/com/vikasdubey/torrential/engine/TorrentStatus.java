package com.vikasdubey.torrential.engine;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * An immutable snapshot of one torrent, safe to hand to any thread. Polling {@link TorrentManager#list}
 * and subscribing with {@link EngineListener} both deliver these.
 *
 * @param id stable identifier: the info hash in lower-case hex. It survives restarts.
 * @param name the torrent's name, or the magnet link's display name (or info hash) until metadata arrives
 * @param totalBytes size of the content; 0 until the metadata of a magnet link is known
 * @param bytesDone bytes in verified pieces
 * @param files per-file progress; empty until the metadata is known
 * @param downloadRate bytes per second received, averaged over the last few seconds
 * @param uploadRate bytes per second sent, averaged over the last few seconds
 * @param downloaded bytes received since the engine started
 * @param uploaded bytes sent since the engine started
 * @param peers peers connected right now, whether we dialled them or they dialled us
 * @param seeds how many of the peers we are downloading from have the complete torrent
 * @param eta time left at the current download rate; empty when not downloading or the rate is zero
 * @param error why the torrent is in {@link TorrentState#ERROR}; empty otherwise
 * @param savePath the directory the content is saved in
 * @param limits this torrent's own speed caps; {@link Bandwidth#UNLIMITED} when none are set
 * @param addedAt when the torrent was added
 */
public record TorrentStatus(
        String id,
        String name,
        TorrentState state,
        long totalBytes,
        long bytesDone,
        List<FileProgress> files,
        long downloadRate,
        long uploadRate,
        long downloaded,
        long uploaded,
        int peers,
        int seeds,
        Optional<Duration> eta,
        Optional<String> error,
        Path savePath,
        Bandwidth limits,
        Instant addedAt) {

    public TorrentStatus {
        files = List.copyOf(files);
    }

    /** Fraction done, from 0 to 1. Zero while the size is unknown. */
    public double progress() {
        return totalBytes == 0 ? 0.0 : (double) bytesDone / totalBytes;
    }

    /** True when every byte is downloaded and verified. */
    public boolean isComplete() {
        return totalBytes > 0 && bytesDone == totalBytes;
    }
}
