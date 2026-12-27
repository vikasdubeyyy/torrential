package com.vikasdubey.torrential.gui.fx;

import com.vikasdubey.torrential.gui.config.AppPrefs;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.Scene;
import javafx.scene.control.Dialog;

/**
 * Applies the chosen {@link Theme} to the main window's scene and to dialogs, and remembers the choice. A dialog
 * is a window of its own, so it does not inherit the main scene's stylesheet and must be styled when it is made.
 */
public final class ThemeManager {
    private final AppPrefs prefs;
    private final List<Scene> scenes = new ArrayList<>();
    private Theme current;

    public ThemeManager(AppPrefs prefs) {
        this.prefs = prefs;
        this.current = Theme.fromId(prefs.theme());
    }

    public Theme current() {
        return current;
    }

    /** Styles this scene now, and again whenever the theme changes. */
    public void register(Scene scene) {
        scenes.add(scene);
        apply(scene);
    }

    /** Styles a dialog with the theme in force at this moment. */
    public void style(Dialog<?> dialog) {
        current.stylesheet().ifPresent(css -> dialog.getDialogPane().getStylesheets().add(css));
    }

    /** Changes the theme everywhere and remembers it. */
    public void set(Theme theme) {
        preview(theme);
        prefs.setTheme(theme.id());
    }

    /** Changes the theme everywhere without remembering it, for trying one out or taking a screenshot. */
    public void preview(Theme theme) {
        current = theme;
        scenes.forEach(this::apply);
    }

    private void apply(Scene scene) {
        scene.getStylesheets().clear();
        current.stylesheet().ifPresent(css -> scene.getStylesheets().add(css));
    }
}
