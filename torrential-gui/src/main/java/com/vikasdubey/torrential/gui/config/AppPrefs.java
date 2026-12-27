package com.vikasdubey.torrential.gui.config;

import java.util.HashMap;
import java.util.Map;
import java.util.prefs.Preferences;

/**
 * The window's own choices, as opposed to the engine's settings: confirmations, the theme, what a double-click
 * does. Each getter falls back to a default, so a missing or unreadable value never stops the app from starting.
 */
public final class AppPrefs {
    /** Where the values are kept. Strings only; the typed getters below do the converting. */
    public interface Backend {
        String get(String key);

        void put(String key, String value);
    }

    /** What a double-click on a torrent does. */
    public enum DoubleClick {
        /** Pause a running torrent or resume a paused one; a finished one opens its folder. */
        TOGGLE("Pause or resume"),
        /** Always open the torrent's folder. */
        OPEN_FOLDER("Open its folder"),
        /** Do nothing. */
        NOTHING("Nothing");

        private final String label;

        DoubleClick(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private final Backend backend;

    public AppPrefs(Backend backend) {
        this.backend = backend;
    }

    /** Stored in java.util.prefs (the registry on Windows). */
    public static AppPrefs userPreferences() {
        Preferences prefs = Preferences.userNodeForPackage(AppPrefs.class);
        return new AppPrefs(new Backend() {
            @Override
            public String get(String key) {
                try {
                    return prefs.get(key, null);
                } catch (IllegalStateException e) {
                    return null;
                }
            }

            @Override
            public void put(String key, String value) {
                try {
                    prefs.put(key, value);
                } catch (IllegalStateException e) {
                    // The store is gone (shutting down); the choice is simply not remembered.
                }
            }
        });
    }

    /** Keeps values in memory only. For tests. */
    public static AppPrefs inMemory() {
        Map<String, String> values = new HashMap<>();
        return new AppPrefs(new Backend() {
            @Override
            public String get(String key) {
                return values.get(key);
            }

            @Override
            public void put(String key, String value) {
                values.put(key, value);
            }
        });
    }

    public boolean confirmExit() {
        return bool("confirmExit", true);
    }

    public void setConfirmExit(boolean value) {
        backend.put("confirmExit", Boolean.toString(value));
    }

    public boolean confirmRemove() {
        return bool("confirmRemove", true);
    }

    public void setConfirmRemove(boolean value) {
        backend.put("confirmRemove", Boolean.toString(value));
    }

    /** The id of the chosen theme, or empty for the default. */
    public String theme() {
        String v = backend.get("theme");
        return v == null || v.isBlank() ? "" : v;
    }

    public void setTheme(String id) {
        backend.put("theme", id == null ? "" : id);
    }

    public DoubleClick doubleClick() {
        try {
            String v = backend.get("doubleClick");
            return v == null ? DoubleClick.TOGGLE : DoubleClick.valueOf(v);
        } catch (IllegalArgumentException e) {
            return DoubleClick.TOGGLE;
        }
    }

    public void setDoubleClick(DoubleClick value) {
        backend.put("doubleClick", value.name());
    }

    private boolean bool(String key, boolean fallback) {
        String v = backend.get(key);
        return v == null ? fallback : Boolean.parseBoolean(v);
    }
}
