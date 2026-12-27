package com.vikasdubey.torrential.gui.fx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ThemeTest {
    @Test
    void everyThemeHasItsOwnIdAndLabel() {
        Set<String> ids = new HashSet<>();
        Set<String> labels = new HashSet<>();
        for (Theme t : Theme.values()) {
            assertTrue(ids.add(t.id()), t.id());
            assertTrue(labels.add(t.label()), t.label());
        }
    }

    @Test
    void everyThemeExceptClassicHasAStylesheetOnTheClasspath() {
        for (Theme t : Theme.values()) {
            assertEquals(t != Theme.CLASSIC, t.stylesheet().isPresent(), t.id());
        }
    }

    @Test
    void anEmptyOrUnknownIdGivesTheClassicLook() {
        assertEquals(Theme.CLASSIC, Theme.fromId(""));
        assertEquals(Theme.CLASSIC, Theme.fromId("from-a-newer-version"));
        assertEquals(Theme.WINAMP, Theme.fromId("winamp"));
    }
}
