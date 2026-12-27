package com.vikasdubey.torrential.engine;

/**
 * How much of one file is downloaded and verified.
 *
 * @param path the file's path inside the torrent, with {@code /} between components
 * @param length the file's size in bytes
 * @param bytesDone bytes of the file that belong to verified pieces
 */
public record FileProgress(String path, long length, long bytesDone) {

    /** Fraction done, from 0 to 1. An empty file counts as done. */
    public double progress() {
        return length == 0 ? 1.0 : (double) bytesDone / length;
    }
}
