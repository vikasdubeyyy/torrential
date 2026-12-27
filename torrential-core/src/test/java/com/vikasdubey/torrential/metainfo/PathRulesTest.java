package com.vikasdubey.torrential.metainfo;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PathRulesTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "readme.txt", "My Movie (2020).mkv", "archive.tar.gz", "CONTENT.txt", "COM10", "a..b", ".hidden",
        "naïve.txt", "Title: Subtitle.mkv", "CON.txt", "trailing.", "trailing ", "C:evil"
    })
    void acceptsNamesThatAreOnlyInconvenientOnWindows(String name) {
        assertDoesNotThrow(() -> PathRules.requireSafeComponent(name));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "..", "a/b", "a\b", "/etc", "tab\tname", "nul\u0000"})
    void rejectsNamesThatCouldEscapeTheFolder(String name) {
        assertThrows(MetainfoException.class, () -> PathRules.requireSafeComponent(name));
    }

    @Test
    void rejectsNameLongerThan255Characters() {
        assertThrows(MetainfoException.class, () -> PathRules.requireSafeComponent("x".repeat(256)));
        assertDoesNotThrow(() -> PathRules.requireSafeComponent("x".repeat(255)));
    }

    @Test
    void validWindowsNamesAreUnchanged() {
        assertEquals("My Movie (2020).mkv", PathRules.windowsSafe("My Movie (2020).mkv"));
        assertEquals("readme.txt", PathRules.windowsSafe("readme.txt"));
    }

    @Test
    void windowsForbiddenCharactersBecomeUnderscores() {
        assertEquals("Title_ Subtitle_.mkv", PathRules.windowsSafe("Title: Subtitle?.mkv"));
        assertEquals("a_b_c_d_e_f.txt", PathRules.windowsSafe("a<b>c\"d|e*f.txt"));
        assertEquals("C_evil", PathRules.windowsSafe("C:evil"));
    }

    @Test
    void aTrailingDotOrSpaceIsReplaced() {
        assertEquals("trailing_", PathRules.windowsSafe("trailing."));
        assertEquals("trailing_", PathRules.windowsSafe("trailing "));
    }

    @Test
    void reservedDeviceNamesGetALeadingUnderscore() {
        assertEquals("_CON.txt", PathRules.windowsSafe("CON.txt"));
        assertEquals("_nul.tar.gz", PathRules.windowsSafe("nul.tar.gz"));
        assertEquals("CONTENT.txt", PathRules.windowsSafe("CONTENT.txt"));
    }
}
