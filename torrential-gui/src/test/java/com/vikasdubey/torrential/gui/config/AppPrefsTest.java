package com.vikasdubey.torrential.gui.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AppPrefsTest {
    @Test
    void defaultsApplyWhenNothingIsStored() {
        AppPrefs p = AppPrefs.inMemory();
        assertTrue(p.confirmExit());
        assertTrue(p.confirmRemove());
        assertEquals("", p.theme());
        assertEquals(AppPrefs.DoubleClick.TOGGLE, p.doubleClick());
    }

    @Test
    void choicesAreRemembered() {
        AppPrefs p = AppPrefs.inMemory();
        p.setConfirmExit(false);
        p.setConfirmRemove(false);
        p.setTheme("amber");
        p.setDoubleClick(AppPrefs.DoubleClick.OPEN_FOLDER);
        assertFalse(p.confirmExit());
        assertFalse(p.confirmRemove());
        assertEquals("amber", p.theme());
        assertEquals(AppPrefs.DoubleClick.OPEN_FOLDER, p.doubleClick());
    }

    @Test
    void anUnknownStoredDoubleClickFallsBackToTheDefault() {
        Map<String, String> values = new HashMap<>();
        values.put("doubleClick", "FROM_A_NEWER_VERSION");
        AppPrefs p = new AppPrefs(new AppPrefs.Backend() {
            @Override
            public String get(String key) {
                return values.get(key);
            }

            @Override
            public void put(String key, String value) {
                values.put(key, value);
            }
        });
        assertEquals(AppPrefs.DoubleClick.TOGGLE, p.doubleClick());
    }
}
