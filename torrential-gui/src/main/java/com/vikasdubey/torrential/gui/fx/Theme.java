package com.vikasdubey.torrential.gui.fx;

import java.net.URL;
import java.util.Arrays;
import java.util.Optional;

/**
 * The skins the window can wear. Each is a stylesheet that recolours the same layout, in the spirit of Winamp's
 * skins: the program does not change, only how it looks. {@link #CLASSIC} uses JavaFX's own look and has no file.
 */
public enum Theme {
    CLASSIC("classic", "Classic", null),
    DARK("dark", "Slate", "/themes/dark.css"),
    WINAMP("winamp", "Metal and LED", "/themes/winamp.css"),
    AMBER("amber", "Amber terminal", "/themes/amber.css"),
    OCEAN("ocean", "Deep ocean", "/themes/ocean.css"),
    SYNTHWAVE("synthwave", "Synthwave", "/themes/synthwave.css");

    private final String id;
    private final String label;
    private final String resource;

    Theme(String id, String label, String resource) {
        this.id = id;
        this.label = label;
        this.resource = resource;
    }

    /** Stable name stored in the preferences. */
    public String id() {
        return id;
    }

    public String label() {
        return label;
    }

    /** The stylesheet to add to a scene, or empty for the classic look (or if the file is missing). */
    public Optional<String> stylesheet() {
        if (resource == null) {
            return Optional.empty();
        }
        URL url = Theme.class.getResource(resource);
        return Optional.ofNullable(url).map(URL::toExternalForm);
    }

    /** The theme with this id; the classic look for an empty or unknown id, such as one from a newer version. */
    public static Theme fromId(String id) {
        return Arrays.stream(values()).filter(t -> t.id.equals(id)).findFirst().orElse(CLASSIC);
    }
}
