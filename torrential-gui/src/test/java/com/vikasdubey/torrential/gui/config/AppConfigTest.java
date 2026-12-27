package com.vikasdubey.torrential.gui.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AppConfigTest {
    private static final Path HOME = Path.of("home");

    @Test
    void defaultsLiveUnderHome() {
        AppConfig c = AppConfig.resolve(List.of(), Optional.empty(), HOME);
        assertEquals(HOME.resolve(".torrential"), c.dataDir());
        assertEquals(HOME.resolve("Downloads").resolve("Torrential"), c.downloadDir());
        assertFalse(c.demo());
    }

    @Test
    void rememberedDataDirBeatsDefaultButNotTheCommandLine() {
        Path stored = Path.of("remembered");
        assertEquals(stored, AppConfig.resolve(List.of(), Optional.of(stored), HOME).dataDir());
        assertEquals(Path.of("cli"), AppConfig.resolve(List.of("--data-dir=cli"), Optional.of(stored), HOME).dataDir());
    }

    @Test
    void parsesOptionsAndIgnoresTheRest() {
        AppConfig c = AppConfig.resolve(List.of("--demo", "--download-dir=dl", "--screenshot=x.png"), Optional.empty(), HOME);
        assertTrue(c.demo());
        assertEquals(Path.of("dl"), c.downloadDir());
    }
}
