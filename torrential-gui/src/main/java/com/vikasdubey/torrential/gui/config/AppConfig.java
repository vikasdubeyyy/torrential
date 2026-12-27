package com.vikasdubey.torrential.gui.config;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Where the app keeps things, resolved from the command line, then the remembered choice, then defaults.
 *
 * @param dataDir     engine state: settings, torrent list, resume data
 * @param downloadDir default save folder, used only when {@code dataDir} is new (the engine then remembers its own)
 * @param demo        run on the in-memory fake instead of the engine
 */
public record AppConfig(Path dataDir, Path downloadDir, boolean demo) {

    /**
     * Understands {@code --data-dir=DIR}, {@code --download-dir=DIR} and {@code --demo}; anything else is ignored
     * (JavaFX and the screenshot option have their own arguments).
     */
    public static AppConfig resolve(List<String> args, Optional<Path> storedDataDir, Path home) {
        Path data = null;
        Path downloads = null;
        boolean demo = false;
        for (String a : args) {
            if (a.startsWith("--data-dir=")) {
                data = Path.of(a.substring("--data-dir=".length()));
            } else if (a.startsWith("--download-dir=")) {
                downloads = Path.of(a.substring("--download-dir=".length()));
            } else if (a.equals("--demo")) {
                demo = true;
            }
        }
        if (data == null) {
            data = storedDataDir.orElse(home.resolve(".torrential"));
        }
        if (downloads == null) {
            downloads = home.resolve("Downloads").resolve("Torrential");
        }
        return new AppConfig(data, downloads, demo);
    }
}
