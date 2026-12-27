package com.vikasdubey.torrential.engine;

/**
 * Totals across every torrent, for a status bar.
 *
 * @param downloadRate bytes per second received, all torrents together
 * @param uploadRate bytes per second sent, all torrents together
 * @param torrents how many torrents are managed
 * @param running how many of them have threads or sockets open (see {@link TorrentState#isRunning})
 * @param listenPort the TCP port peers connect to; useful when the setting was 0
 */
public record EngineStats(long downloadRate, long uploadRate, int torrents, int running, int listenPort) { }
