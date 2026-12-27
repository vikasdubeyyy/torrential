package com.vikasdubey.torrential.gui.service;

/** One file of a torrent and how much of it is done (0.0 to 1.0). */
public record FileStatus(String path, long size, double progress) {
}
