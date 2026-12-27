package com.vikasdubey.torrential.gui.link;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Makes Torrential one of the apps Windows offers for {@code magnet:} links and {@code .torrent} files, by writing the
 * keys an app is expected to write under the current user's registry. It never runs by itself: the Preferences window
 * calls {@link #register} only after the user asks and confirms.
 *
 * <p>Windows 10 and 11 do not let an app make itself the default. An app can only <em>declare</em> that it is able to open a
 * link type, which adds it to the list in Settings, Default apps; the user then picks it there. So registering has two
 * steps, and {@link Status#AVAILABLE} is the state in between. Nothing this class writes touches the program that is the
 * default now (qBittorrent, for example).
 */
public final class LinkHandler {
    /** The settings page where the user picks Torrential, opened straight to this app's list. */
    public static final String DEFAULT_APPS_URI = "ms-settings:defaultapps?registeredAppUser=Torrential";

    private static final String APP_KEY = "HKCU\\Software\\Torrential";
    private static final String REGISTERED_APPS_KEY = "HKCU\\Software\\RegisteredApplications";
    private static final String MAGNET_CLASS_KEY = "HKCU\\Software\\Classes\\Torrential.Magnet";
    private static final String TORRENT_CLASS_KEY = "HKCU\\Software\\Classes\\Torrential.Torrent";
    private static final String OPEN_WITH_KEY = "HKCU\\Software\\Classes\\.torrent\\OpenWithProgids";
    /** Where Windows records the user's own choice of program for magnet links. */
    private static final String USER_CHOICE_KEY =
            "HKCU\\Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\magnet\\UserChoice";
    /** The older, simpler registration an earlier build wrote. Removed on unregister, only if it points at this app. */
    private static final String LEGACY_MAGNET_KEY = "HKCU\\Software\\Classes\\magnet";

    /** Where this app's registration stands. */
    public enum Status {
        /** Windows is set to open magnet links with Torrential. */
        REGISTERED,
        /** Torrential is in Windows' list of apps for magnet links, but the user has not chosen it yet. */
        AVAILABLE,
        /** Torrential has not declared itself to Windows. */
        NOT_REGISTERED,
        /** Not Windows, or no launcher file was found to register. */
        UNSUPPORTED
    }

    /** Runs a command and reports its exit code and output. Replaceable so tests need not touch the registry. */
    public interface Runner {
        Result run(List<String> command) throws IOException;

        record Result(int exitCode, String output) { }
    }

    private final Runner runner;
    private final boolean windows;
    private final Optional<String> launcher;

    public LinkHandler(Runner runner, boolean windows, Optional<String> launcher) {
        this.runner = runner;
        this.windows = windows;
        this.launcher = launcher;
    }

    /** The real thing: runs {@code reg.exe} on Windows, with the launcher found next to the app. */
    public static LinkHandler system() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Optional<String> launcher = locateLauncher(System.getProperty("torrential.launcher"), Path.of("").toAbsolutePath())
                .map(Path::toString);
        return new LinkHandler(LinkHandler::runProcess, windows, launcher);
    }

    /**
     * What browsers should start: the path named by {@code override} if it exists (the packaged app sets this to its
     * own {@code Torrential.exe}), else {@code scripts/torrential.cmd} in the working folder or one of its three
     * parents, which is how a build run from the source folder is started.
     */
    static Optional<Path> locateLauncher(String override, Path startDir) {
        if (override != null && !override.isBlank() && Files.isRegularFile(Path.of(override))) {
            return Optional.of(Path.of(override).toAbsolutePath().normalize());
        }
        Path dir = startDir;
        for (int i = 0; i < 4 && dir != null; i++, dir = dir.getParent()) {
            Path candidate = dir.resolve("scripts").resolve("torrential.cmd");
            if (Files.isRegularFile(candidate)) {
                return Optional.of(candidate.toAbsolutePath());
            }
        }
        return Optional.empty();
    }

    /** True when registering is possible here. */
    public boolean available() {
        return windows && launcher.isPresent();
    }

    /** The command Windows runs for a link: the launcher, then the link in quotes. */
    static String command(String launcher) {
        return "\"" + launcher + "\" \"%1\"";
    }

    /**
     * Text of a {@code .reg} file that declares Torrential to Windows: the application's capabilities (what the Default
     * apps page lists), the two classes those capabilities point at (what to run for a magnet link and a torrent file),
     * and an entry that offers Torrential under "Open with" for {@code .torrent} files.
     */
    static String registryFile(String launcher) {
        String command = quote(command(launcher));
        String icon = quote(launcher + ",0");
        return "Windows Registry Editor Version 5.00\r\n\r\n"
                + "[" + hkcu(APP_KEY) + "\\Capabilities]\r\n"
                + "\"ApplicationName\"=\"Torrential\"\r\n"
                + "\"ApplicationDescription\"=\"A BitTorrent client\"\r\n"
                + "\"ApplicationIcon\"=" + icon + "\r\n\r\n"
                + "[" + hkcu(APP_KEY) + "\\Capabilities\\URLAssociations]\r\n\"magnet\"=\"Torrential.Magnet\"\r\n\r\n"
                + "[" + hkcu(APP_KEY) + "\\Capabilities\\FileAssociations]\r\n\".torrent\"=\"Torrential.Torrent\"\r\n\r\n"
                + "[" + hkcu(REGISTERED_APPS_KEY) + "]\r\n\"Torrential\"=\"Software\\\\Torrential\\\\Capabilities\"\r\n\r\n"
                + "[" + hkcu(MAGNET_CLASS_KEY) + "]\r\n@=\"URL:Magnet link\"\r\n\"URL Protocol\"=\"\"\r\n\r\n"
                + "[" + hkcu(MAGNET_CLASS_KEY) + "\\DefaultIcon]\r\n@=" + icon + "\r\n\r\n"
                + "[" + hkcu(MAGNET_CLASS_KEY) + "\\shell\\open\\command]\r\n@=" + command + "\r\n\r\n"
                + "[" + hkcu(TORRENT_CLASS_KEY) + "]\r\n@=\"BitTorrent file\"\r\n\r\n"
                + "[" + hkcu(TORRENT_CLASS_KEY) + "\\DefaultIcon]\r\n@=" + icon + "\r\n\r\n"
                + "[" + hkcu(TORRENT_CLASS_KEY) + "\\shell\\open\\command]\r\n@=" + command + "\r\n\r\n"
                + "[" + hkcu(OPEN_WITH_KEY) + "]\r\n\"Torrential.Torrent\"=hex(0):\r\n";
    }

    /** A value in .reg syntax: in quotes, with backslashes and quotes escaped. */
    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** {@code reg import} wants the long root name. */
    private static String hkcu(String key) {
        return key.replaceFirst("^HKCU", "HKEY_CURRENT_USER");
    }

    public Status status() {
        if (!available()) {
            return Status.UNSUPPORTED;
        }
        try {
            Runner.Result choice = runner.run(List.of("reg", "query", USER_CHOICE_KEY, "/v", "ProgId"));
            if (choice.exitCode() == 0 && choice.output().contains("Torrential.Magnet")) {
                return Status.REGISTERED;
            }
            Runner.Result declared = runner.run(List.of("reg", "query", APP_KEY + "\\Capabilities\\URLAssociations", "/v", "magnet"));
            return declared.exitCode() == 0 && declared.output().contains("Torrential.Magnet")
                    ? Status.AVAILABLE : Status.NOT_REGISTERED;
        } catch (IOException e) {
            return Status.NOT_REGISTERED;
        }
    }

    /** Declares Torrential to Windows. The user still has to pick it in Settings, Default apps. */
    public void register() throws IOException {
        requireAvailable();
        Path file = Files.createTempFile("torrential-links", ".reg");
        try {
            // .reg files are read as UTF-16 with a byte-order mark; that keeps non-English folder names intact.
            byte[] body = registryFile(launcher.get()).getBytes(StandardCharsets.UTF_16LE);
            byte[] bytes = new byte[body.length + 2];
            bytes[0] = (byte) 0xFF;
            bytes[1] = (byte) 0xFE;
            System.arraycopy(body, 0, bytes, 2, body.length);
            Files.write(file, bytes);
            Runner.Result r = runner.run(List.of("reg", "import", file.toString()));
            if (r.exitCode() != 0) {
                throw new IOException("Windows refused the change: " + r.output().strip());
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /**
     * Removes what {@link #register} wrote, and the older style of registration if it points at this app. Keys that are
     * already gone are not an error. The user's own choice in Settings is left alone; Windows ignores it once Torrential
     * is no longer registered.
     */
    public void unregister() throws IOException {
        requireAvailable();
        runner.run(List.of("reg", "delete", APP_KEY, "/f"));
        runner.run(List.of("reg", "delete", REGISTERED_APPS_KEY, "/v", "Torrential", "/f"));
        runner.run(List.of("reg", "delete", MAGNET_CLASS_KEY, "/f"));
        runner.run(List.of("reg", "delete", TORRENT_CLASS_KEY, "/f"));
        runner.run(List.of("reg", "delete", OPEN_WITH_KEY, "/v", "Torrential.Torrent", "/f"));
        Runner.Result legacy = runner.run(List.of("reg", "query", LEGACY_MAGNET_KEY + "\\shell\\open\\command", "/ve"));
        if (legacy.exitCode() == 0 && legacy.output().toLowerCase(Locale.ROOT).contains(launcher.get().toLowerCase(Locale.ROOT))) {
            runner.run(List.of("reg", "delete", LEGACY_MAGNET_KEY, "/f"));
        }
    }

    private void requireAvailable() throws IOException {
        if (!available()) {
            throw new IOException("Registering links is only supported on Windows, with the launcher present");
        }
    }

    private static Runner.Result runProcess(List<String> command) throws IOException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        try {
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException("Timed out running " + command.get(0));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted running " + command.get(0), e);
        }
        return new Runner.Result(p.exitValue(), out);
    }
}
