package com.vikasdubey.torrential.metainfo;

import java.util.List;

/**
 * One file in the torrent.
 *
 * @param path name components relative to the download directory, validated for safety.
 *        The first component is always the torrent name, in both single-file and multi-file torrents.
 * @param length size in bytes
 */
public record TorrentFile(List<String> path, long length) {

    public TorrentFile {
        path = List.copyOf(path);
        if (path.isEmpty()) {
            throw new MetainfoException("file path is empty");
        }
        path.forEach(PathRules::requireSafeComponent);
        if (length < 0) {
            throw new MetainfoException("file length is negative: " + length);
        }
    }
}
