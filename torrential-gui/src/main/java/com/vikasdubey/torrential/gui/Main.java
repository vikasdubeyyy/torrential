package com.vikasdubey.torrential.gui;

import javafx.application.Application;

/** Launcher kept separate from the Application subclass so the jar also starts from the classpath. */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        Application.launch(TorrentialApp.class, args);
    }
}
