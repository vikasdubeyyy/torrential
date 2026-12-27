/**
 * The engine API a front end codes against. Everything a CLI or GUI needs is in this package; the
 * other packages are protocol internals.
 *
 * <pre>
 * TorrentManager manager = TorrentManager.open(dataDir, EngineSettings.defaults(downloads));
 * manager.addListener(new EngineListener() { ... });          // or poll manager.list()
 * TorrentStatus s = manager.addTorrent(bytes, null);          // or manager.addMagnet(uri, null)
 * manager.pause(s.id());  manager.resume(s.id());  manager.remove(s.id(), deleteData);
 * manager.setTorrentLimits(s.id(), new Bandwidth(down, up));
 * manager.updateSettings(manager.settings().withGlobalLimits(new Bandwidth(down, up)));
 * manager.close();                                            // stops everything, saves state
 * </pre>
 *
 * <ul>
 *   <li>{@link com.vikasdubey.torrential.engine.TorrentManager}: holds many torrents; the one entry point.</li>
 *   <li>{@link com.vikasdubey.torrential.engine.TorrentStatus}: immutable snapshot of a torrent
 *       ({@link com.vikasdubey.torrential.engine.FileProgress} per file).</li>
 *   <li>{@link com.vikasdubey.torrential.engine.TorrentState}: QUEUED, FETCHING_METADATA, CHECKING,
 *       DOWNLOADING, SEEDING, PAUSED, ERROR.</li>
 *   <li>{@link com.vikasdubey.torrential.engine.EngineListener}: subscription callbacks, no UI types.</li>
 *   <li>{@link com.vikasdubey.torrential.engine.EngineSettings} and
 *       {@link com.vikasdubey.torrential.engine.Bandwidth}: settings and speed caps, global and per torrent.</li>
 *   <li>{@link com.vikasdubey.torrential.engine.EngineStats}: totals for a status bar.</li>
 *   <li>{@link com.vikasdubey.torrential.engine.TorrentSession}: one torrent end to end. The manager
 *       uses it, and the command line still does.</li>
 * </ul>
 *
 * <p>Every method of {@code TorrentManager} is safe to call from any thread, and none runs a download
 * on the caller's thread. Everything is saved under the data directory, so a restart resumes where
 * the last run stopped.
 */
package com.vikasdubey.torrential.engine;
