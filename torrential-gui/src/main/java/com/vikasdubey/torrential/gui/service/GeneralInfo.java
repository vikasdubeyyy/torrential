package com.vikasdubey.torrential.gui.service;

import java.time.Instant;

/**
 * Facts for the General tab that are not in the table's status: totals moved since the engine started, where the
 * content is saved, when it was added.
 *
 * @param id the torrent's id, which is its info hash for the real engine
 * @param savePath the folder the content is saved in
 * @param addedAt when the torrent was added
 * @param downloaded bytes received since the engine started
 * @param uploaded bytes sent since the engine started
 */
public record GeneralInfo(String id, String savePath, Instant addedAt, long downloaded, long uploaded) {
}
