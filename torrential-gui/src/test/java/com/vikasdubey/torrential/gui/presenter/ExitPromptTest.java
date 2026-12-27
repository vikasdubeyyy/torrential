package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ExitPromptTest {
    @Test
    void saysWhatClosingInterrupts() {
        assertEquals("Exit Torrential?", ExitPrompt.message(0));
        assertEquals("1 torrent is running. It stops while Torrential is closed.", ExitPrompt.message(1));
        assertEquals("3 torrents are running. They stop while Torrential is closed.", ExitPrompt.message(3));
    }
}
