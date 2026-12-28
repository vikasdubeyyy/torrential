# Torrential

A BitTorrent client written from scratch in Java 25, as a learning project.
The goal is to understand every layer of the protocol, so the engine is built
from the specs and uses no third-party BitTorrent libraries. It has a
command-line front end and a JavaFX desktop app.

![Torrential's desktop app in demo mode: a list of torrents with their progress and speeds](docs/screenshot.png)

## What it does

- Single-file and multi-file torrents, with parallel peers, rarest-first piece selection and resume.
- Seeding, with tit-for-tat choking.
- Magnet links: the metadata is looked for in every source at once (the link's `.torrent` address and direct
  peers, its trackers and the DHT). The desktop app repeats the search for up to five minutes; the command line
  makes one pass.
- HTTP, HTTPS and UDP trackers, the DHT, peer exchange and web seeds.
- Download and upload speed limits.
- A desktop app with a download queue, per-torrent limits, filters, skins, and optional registration on
  Windows for magnet links and `.torrent` files.

## Modules

| Module            | Purpose                                                              |
|-------------------|----------------------------------------------------------------------|
| `torrential-core` | Protocol engine. No `main()`, no console output.                      |
| `torrential-cli`  | Command-line front end. Depends on core only.                         |
| `torrential-gui`  | JavaFX front end (OpenJFX 21). Talks to the engine through a `TorrentService` port. |

The engine depends only on the standard library. The desktop app adds OpenJFX. Tests use JUnit 5.

## Specs

| BEP    | Subject                                   |
|--------|-------------------------------------------|
| 3      | The core protocol                         |
| 5, 32  | DHT, and its IPv6 extension               |
| 7, 23  | IPv6 and compact peer lists from trackers |
| 9, 10  | Metadata exchange and the extension protocol |
| 11     | Peer exchange                             |
| 15     | UDP trackers                              |
| 19     | Web seeds                                 |
| 42     | DHT security extension                    |

## Build and run

You need JDK 25 or newer and Maven. The scripts are written for Windows PowerShell; on other systems,
use the Maven commands (Windows is the only system this has been run on).

### Desktop app

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-gui.ps1
```

Or with Maven directly:

```powershell
mvn -q install -DskipTests
mvn -pl torrential-gui javafx:run
```

Pass options with `-Djavafx.args="--demo"` (several options are separated by spaces):

- `--data-dir=DIR`: where the engine keeps its settings and torrent list (default: the folder chosen in Preferences, else `~/.torrential`).
- `--download-dir=DIR`: default save folder for a new data directory (default `~/Downloads/Torrential`).
- `--demo`: run on made-up torrents instead of the engine.
- `--add=FILE.torrent|MAGNET`: add a torrent on start-up.

`scripts\package-app.ps1` builds `Torrential.exe` with its own Java runtime, and a setup program if the
WiX Toolset 3 is available. The build is unsigned unless you give it a certificate, so Windows may warn
about it or block it. The script's header explains signing.

### Command line

```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-cli.ps1
java -jar dist\torrential-cli-0.1.0-SNAPSHOT.jar inspect FILE.torrent
java -jar dist\torrential-cli-0.1.0-SNAPSHOT.jar download FILE.torrent --out DIR
java -jar dist\torrential-cli-0.1.0-SNAPSHOT.jar magnet "magnet:?xt=urn:btih:..." --out DIR
```

The two jars must stay in the same folder, because the command-line jar's manifest names the core jar.

`download` and `magnet` fetch whatever is missing in `DIR`, then keep seeding until Ctrl+C. Running the
same command again resumes: pieces already on disk that match their hashes are not downloaded again. Options:

- `--port N` (default 6881): the port peers connect to. Forward it on your router to accept incoming peers. Without forwarding, downloading still works.
- `--connections N` (default 8): how many peers to download from at once.
- `--no-seed`: exit once the download is complete.
- `--max-down KIB` and `--max-up KIB`: cap download and upload speed in KiB per second. Leave them out for no limit.
- `--no-dht`: do not join the DHT. By default the client joins it on the UDP port, which finds peers for torrents without a working tracker.
- `--verbose`: log per-peer and per-attempt detail.

## Using the engine from another front end

The front door is in the package `com.vikasdubey.torrential.engine`. The desktop app uses it; the command
line drives the lower-level `TorrentSession` directly.

```java
TorrentManager manager = TorrentManager.open(dataDir, EngineSettings.defaults(downloadsDir));
manager.addListener(new EngineListener() {
    @Override public void torrentUpdated(TorrentStatus status) { /* hop to your UI thread */ }
});
TorrentStatus added = manager.addTorrent(Files.readAllBytes(file), null);   // or addMagnet(uri, null)
manager.pause(added.id());  manager.resume(added.id());  manager.remove(added.id(), false);
manager.setTorrentLimits(added.id(), new Bandwidth(200 * 1024, 0));
manager.updateSettings(manager.settings().withGlobalLimits(new Bandwidth(0, 100 * 1024)));
manager.close();
```

- One `TorrentManager` holds many torrents. They share one TCP port (and the DHT's UDP port), the global speed limits, and a download queue (`maxActiveDownloads`).
- `TorrentStatus` is an immutable snapshot: state, progress, per-file progress, speeds, peers, seeds, ETA, error. Poll `list()` or subscribe with `EngineListener`; listener calls come from one engine thread.
- States: `QUEUED`, `FETCHING_METADATA` (magnet), `CHECKING`, `DOWNLOADING`, `SEEDING`, `PAUSED`, `ERROR`.
- Settings and the torrent list are saved as plain files in the data directory, so torrents resume after a restart.

## Testing

```powershell
mvn test
```

Tests run offline by default. The network tests are opt-in (`-Dtorrential.network=true`) and use only
legal, well-seeded torrents such as the Debian ISOs.

## Status and known gaps

A learning project, not a finished product.

- The desktop app's Peers and Trackers tabs are empty: the engine does not report that data yet.
- No file priorities, categories or choosing which files to download.
- Downloading over real peers has not been checked from the desktop app.
- One test, `TorrentManagerTest.aTorrentIsDownloadedFromAnotherManagerAndThenSeeds`, is flaky.

Only download and share files you have the right to.

## Licence

[MIT](LICENSE)
