package com.vikasdubey.torrential.cli;

import com.vikasdubey.torrential.bencode.BencodeException;
import com.vikasdubey.torrential.dht.DhtNode;
import com.vikasdubey.torrential.download.DownloadListener;
import com.vikasdubey.torrential.engine.Bandwidth;
import com.vikasdubey.torrential.engine.TorrentSession;
import com.vikasdubey.torrential.magnet.MagnetLink;
import com.vikasdubey.torrential.magnet.MagnetResolver;
import com.vikasdubey.torrential.metainfo.MetainfoException;
import com.vikasdubey.torrential.metainfo.Torrent;
import com.vikasdubey.torrential.metainfo.TorrentFile;
import com.vikasdubey.torrential.metainfo.TorrentParser;
import com.vikasdubey.torrential.peer.PeerId;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Command-line front end. It parses arguments, prints progress, and hands the work to
 * {@link TorrentSession} and {@link MagnetResolver}, which is where the protocol lives.
 *
 * <pre>
 * torrential inspect FILE.torrent
 * torrential download FILE.torrent --out DIR [--port N] [--connections N] [--no-seed]
 * torrential magnet "magnet:?xt=..." --out DIR [--port N] [--connections N] [--no-seed]
 * </pre>
 */
public final class Main {

    static final int DEFAULT_PORT = 6881;
    static final int DEFAULT_CONNECTIONS = 8;
    static final Duration METADATA_TIMEOUT = Duration.ofSeconds(60);

    private static final String DOWNLOAD_USAGE =
            "usage: torrential download FILE.torrent --out DIR [--port N] [--connections N] [--no-seed] "
                    + "[--max-down KIB] [--max-up KIB]";
    private static final String MAGNET_USAGE =
            "usage: torrential magnet \"magnet:?...\" --out DIR [--port N] [--connections N] [--no-seed] "
                    + "[--max-down KIB] [--max-up KIB]";

    private static final String USAGE = """
            usage:
              torrential inspect FILE.torrent
              torrential download FILE.torrent --out DIR [--port N] [--connections N] [--no-seed] [--max-down KIB] [--max-up KIB]
              torrential magnet "magnet:?..." --out DIR [--port N] [--connections N] [--no-seed] [--max-down KIB] [--max-up KIB]

            download and magnet fetch what is missing in DIR, then keep seeding on PORT until Ctrl+C,
            unless --no-seed is given. magnet first fetches the torrent's metadata from the link's
            trackers, peers, and the DHT. The DHT runs on UDP PORT unless --no-dht is given.
            Forward PORT on your router to accept incoming peers.
            --max-down and --max-up cap download and upload speed in KiB per second. Leave them out
            for no limit. --verbose adds per-peer and per-attempt detail to the log on stderr.
            """;

    private Main() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /**
     * Runs one command.
     *
     * @return the exit status: 0 on success, 1 on a failure while running, 2 on bad usage
     */
    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            out.print(USAGE);
            return args.length == 0 ? 2 : 0;
        }
        return switch (args[0]) {
            case "inspect" -> inspect(args, out, err);
            case "download" -> transfer(args, out, err, false);
            case "magnet" -> transfer(args, out, err, true);
            default -> {
                err.println("unknown command: " + args[0]);
                err.print(USAGE);
                yield 2;
            }
        };
    }

    private static int inspect(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2) {
            err.println("usage: torrential inspect FILE.torrent");
            return 2;
        }
        Torrent torrent;
        try {
            torrent = load(Path.of(args[1]));
        } catch (IOException | MetainfoException | BencodeException e) {
            err.println("error: " + e.getMessage());
            return 1;
        }

        out.println("name:        " + torrent.info().name());
        out.println("info hash:   " + torrent.infoHash().hex());
        out.println("size:        " + torrent.info().totalLength() + " bytes");
        out.println("pieces:      " + torrent.info().pieceCount() + " of " + torrent.info().pieceLength() + " bytes");
        out.println("tracker:     " + (torrent.announce() == null ? "(none)" : torrent.announce()));
        out.println("files:");
        for (TorrentFile file : torrent.info().files()) {
            out.println("  " + String.join("/", file.path()) + " (" + file.length() + " bytes)");
        }
        return 0;
    }

    /** The download and magnet commands: they differ only in where the torrent comes from. */
    private static int transfer(String[] args, PrintStream out, PrintStream err, boolean magnet) {
        String source = null;
        Path outputDirectory = null;
        int port = DEFAULT_PORT;
        int connections = DEFAULT_CONNECTIONS;
        long maxDownKiB = 0;
        long maxUpKiB = 0;
        boolean seed = true;
        boolean useDht = true;
        boolean verbose = false;
        try {
            for (int i = 1; i < args.length; i++) {
                switch (args[i]) {
                    case "--out" -> outputDirectory = Path.of(valueAfter(args, i++, "--out"));
                    case "--port" -> port = Integer.parseInt(valueAfter(args, i++, "--port"));
                    case "--connections" -> connections = Integer.parseInt(valueAfter(args, i++, "--connections"));
                    case "--no-seed" -> seed = false;
                    case "--max-down" -> maxDownKiB = Long.parseLong(valueAfter(args, i++, "--max-down"));
                    case "--max-up" -> maxUpKiB = Long.parseLong(valueAfter(args, i++, "--max-up"));
                    case "--no-dht" -> useDht = false;
                    case "--verbose" -> verbose = true;
                    default -> {
                        if (source != null) {
                            throw new IllegalArgumentException("unexpected argument: " + args[i]);
                        }
                        source = args[i];
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            err.println(magnet ? MAGNET_USAGE : DOWNLOAD_USAGE);
            return 2;
        }
        if (source == null || outputDirectory == null) {
            err.println(magnet ? MAGNET_USAGE : DOWNLOAD_USAGE);
            return 2;
        }
        if (port < 1 || port > 65535 || connections < 1 || maxDownKiB < 0 || maxUpKiB < 0) {
            err.println("error: --port must be 1..65535, --connections at least 1, and the limits zero or more");
            return 2;
        }
        Logging.configure(verbose, err);

        PeerId ourId = PeerId.generate();
        DhtNode dht = useDht ? startDht(port, out, err) : null;
        try {
            Torrent torrent = magnet
                    ? resolveMagnet(source, ourId, port, dht, out)
                    : load(Path.of(source));
            Files.createDirectories(outputDirectory);

            TorrentSession session = new TorrentSession(torrent, outputDirectory, ourId, port, connections,
                    new Progress(torrent.info().pieceCount(), out), dht);
            session.setBandwidth(new Bandwidth(maxDownKiB * 1024, maxUpKiB * 1024));
            if (seed) {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> closeQuietly(session)));
            }
            out.println("downloading " + torrent.info().name() + " into " + outputDirectory.toAbsolutePath());
            session.run(seed);
            out.println(seed ? "stopped seeding" : "download complete");
            return 0;
        } catch (IOException | MetainfoException | BencodeException | IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            return 1;
        } finally {
            if (dht != null) {
                dht.close();
            }
        }
    }

    /**
     * Starts the DHT on the UDP port and joins it through the well-known nodes. A DHT that cannot
     * start is reported as a warning, and the command carries on without it.
     */
    private static DhtNode startDht(int port, PrintStream out, PrintStream err) {
        DhtNode dht = null;
        try {
            dht = new DhtNode(port);
            dht.start();
            out.println("joining the DHT on UDP port " + port + "...");
            List<DhtNode.SeedResult> seeds = dht.bootstrap(DhtNode.defaultBootstrapNodes());
            long answered = seeds.stream().filter(DhtNode.SeedResult::answered).count();
            out.println("DHT: " + answered + " of " + seeds.size() + " seeds answered, "
                    + dht.routingTableSize() + " nodes known");
            if (answered == 0) {
                err.println("warning: no DHT seed answered; peers will come from the trackers only");
            }
            return dht;
        } catch (IOException e) {
            if (dht != null) {
                dht.close();
            }
            err.println("warning: DHT unavailable: " + e.getMessage());
            return null;
        }
    }

    private static Torrent resolveMagnet(String text, PeerId ourId, int port, DhtNode dht, PrintStream out)
            throws IOException {
        MagnetLink link = MagnetLink.parse(text);
        out.println("fetching metadata for " + link.infoHash().hex() + "...");
        return MagnetResolver.resolve(link, ourId, port, METADATA_TIMEOUT, dht);
    }

    private static String valueAfter(String[] args, int flagIndex, String flag) {
        if (flagIndex + 1 >= args.length) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return args[flagIndex + 1];
    }

    private static Torrent load(Path file) throws IOException {
        return TorrentParser.parse(Files.readAllBytes(file));
    }

    private static void closeQuietly(TorrentSession session) {
        try {
            session.close();
        } catch (IOException ignored) {
            // Shutting down; nothing useful to do with a failure here.
        }
    }

    /** Prints progress each time another twentieth of the pieces are done, and at the end. */
    private static final class Progress implements DownloadListener {

        private final int totalPieces;
        private final int step;
        private final PrintStream out;

        Progress(int totalPieces, PrintStream out) {
            this.totalPieces = totalPieces;
            this.step = Math.max(1, totalPieces / 20);
            this.out = out;
        }

        @Override
        public synchronized void pieceVerified(int pieceIndex, int completedPieces, int totalPieces) {
            if (completedPieces % step == 0 || completedPieces == totalPieces) {
                out.printf("%3d%%  %d / %d pieces%n", completedPieces * 100 / totalPieces, completedPieces, totalPieces);
            }
        }

        @Override
        public void peerFailed(InetSocketAddress peer, String reason) {
            // Dropped peers are normal in a swarm, so they are not printed one by one.
        }
    }
}
