package com.vikasdubey.torrential.gui.config;

import java.nio.file.Path;
import java.util.Optional;
import java.util.prefs.Preferences;

/** Remembers app-level choices that cannot live inside the engine's own data directory. */
public interface ConfigStore {
    Optional<Path> dataDir();

    void setDataDir(Path dir);

    /** Backed by java.util.prefs (the registry on Windows). */
    static ConfigStore userPreferences() {
        Preferences prefs = Preferences.userNodeForPackage(ConfigStore.class);
        return new ConfigStore() {
            @Override
            public Optional<Path> dataDir() {
                String v = prefs.get("dataDir", null);
                return v == null || v.isBlank() ? Optional.empty() : Optional.of(Path.of(v));
            }

            @Override
            public void setDataDir(Path dir) {
                prefs.put("dataDir", dir.toString());
            }
        };
    }
}
