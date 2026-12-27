package com.vikasdubey.torrential.gui.presenter;

/** The wording of the confirmation shown when the window is closed. */
public final class ExitPrompt {
    private ExitPrompt() {
    }

    /** What closing will interrupt: running torrents stop transferring while the app is closed. */
    public static String message(int running) {
        if (running <= 0) {
            return "Exit Torrential?";
        }
        return running == 1
                ? "1 torrent is running. It stops while Torrential is closed."
                : running + " torrents are running. They stop while Torrential is closed.";
    }
}
