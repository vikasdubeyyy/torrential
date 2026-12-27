package com.vikasdubey.torrential.metainfo;

import java.time.Instant;
import java.util.List;

/**
 * A parsed {@code .torrent} file.
 *
 * @param announce primary tracker URL, or {@code null} for a trackerless torrent
 * @param announceList tiers of tracker URLs from {@code announce-list}; empty if absent
 * @param creationDate when the torrent was created, or {@code null} if absent
 * @param comment free-text comment, or {@code null} if absent
 * @param createdBy name of the tool that created the torrent, or {@code null} if absent
 * @param infoHash SHA-1 of the exact bytes of the {@code info} dictionary
 * @param info the parsed {@code info} dictionary
 * @param infoDictionary the raw bytes of the {@code info} dictionary, as read from the file
 * @param webSeeds HTTP URLs from {@code url-list} (BEP 19) that serve the content directly; empty if absent
 */
public record Torrent(
        String announce,
        List<List<String>> announceList,
        Instant creationDate,
        String comment,
        String createdBy,
        Sha1Hash infoHash,
        TorrentInfo info,
        byte[] infoDictionary,
        List<String> webSeeds) {

    public Torrent {
        announceList = announceList.stream().map(List::copyOf).toList();
        infoDictionary = infoDictionary.clone();
        webSeeds = List.copyOf(webSeeds);
    }

    /**
     * The exact bytes of the {@code info} dictionary, which hash to {@link #infoHash}. A peer
     * that wants the torrent's metadata gets these bytes, so they are kept as they were read.
     */
    @Override
    public byte[] infoDictionary() {
        return infoDictionary.clone();
    }
}
