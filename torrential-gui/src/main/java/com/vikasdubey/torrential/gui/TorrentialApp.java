package com.vikasdubey.torrential.gui;

import com.vikasdubey.torrential.engine.EngineSettings;
import com.vikasdubey.torrential.engine.TorrentManager;
import com.vikasdubey.torrential.gui.config.AppConfig;
import com.vikasdubey.torrential.gui.config.AppPrefs;
import com.vikasdubey.torrential.gui.config.ConfigStore;
import com.vikasdubey.torrential.gui.fx.MainWindow;
import com.vikasdubey.torrential.gui.fx.Theme;
import com.vikasdubey.torrential.gui.fx.ThemeManager;
import com.vikasdubey.torrential.gui.link.InstanceLink;
import com.vikasdubey.torrential.gui.link.LinkArgs;
import com.vikasdubey.torrential.gui.link.LinkHandler;
import com.vikasdubey.torrential.gui.presenter.MainPresenter;
import com.vikasdubey.torrential.gui.presenter.SettingsPresenter;
import com.vikasdubey.torrential.gui.service.FakeTorrentService;
import com.vikasdubey.torrential.gui.service.ManagerTorrentService;
import com.vikasdubey.torrential.gui.service.TorrentService;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import javafx.util.Duration;

/**
 * JavaFX entry point. Runs on the real engine, or on {@link FakeTorrentService} with {@code --demo}.
 * Options: {@code --data-dir=DIR}, {@code --download-dir=DIR}, {@code --demo}, and
 * {@code --add=FILE.torrent|MAGNET} (add on start-up), {@code --screenshot=FILE.png} (saves the window after a moment and exits, for checking the layout headlessly;
 * with {@code --demo}, {@code --screenshot-tab=N} shows details tab N first), {@code --theme=ID} (try a skin without remembering it), {@code --allow-multiple} (do not hand over to a running copy).
 * Words that are a magnet link or a {@code .torrent} path are added on start-up, or passed to the copy already running.
 */
public final class TorrentialApp extends Application {
    private ScheduledExecutorService ticker;
    private MainPresenter presenter;
    private AutoCloseable backend;
    private InstanceLink instanceLink;

    /** Where the running copy publishes how a second launch can reach it. */
    private static final Path INSTANCE_FILE = Path.of(System.getProperty("user.home"), ".torrential-instance");

    @Override
    public void start(Stage stage) {
        List<String> args = getParameters().getRaw();
        ConfigStore store = ConfigStore.userPreferences();
        AppConfig config = AppConfig.resolve(args, store.dataDir(), Path.of(System.getProperty("user.home")));

        LinkArgs.Links links = LinkArgs.parse(args);
        // One window per person: a second launch (a clicked magnet link, say) passes its link on and exits.
        boolean single = !config.demo() && !args.contains("--allow-multiple")
                && args.stream().noneMatch(a -> a.startsWith("--screenshot"));
        if (single && InstanceLink.forward(INSTANCE_FILE, LinkArgs.toLines(links))) {
            Platform.exit();
            return;
        }

        TorrentService service;
        try {
            service = openBackend(config);
        } catch (IOException e) {
            Alert alert = new Alert(Alert.AlertType.ERROR, "Could not open the data folder " + config.dataDir()
                    + ":\n" + e.getMessage() + "\n\nStart with --data-dir=FOLDER to use another one.", ButtonType.OK);
            alert.showAndWait();
            Platform.exit();
            return;
        }

        AppPrefs prefs = AppPrefs.userPreferences();
        ThemeManager themes = new ThemeManager(prefs);
        MainWindow window = new MainWindow(stage, service, new SettingsPresenter(service, store, config.dataDir()),
                prefs, themes, LinkHandler.system());
        presenter = window.presenter();
        Scene scene = new Scene(window.root(), 1100, 700);
        themes.register(scene);
        args.stream().filter(a -> a.startsWith("--theme=")).findFirst()
                .ifPresent(a -> themes.preview(Theme.fromId(a.substring("--theme=".length()))));
        loadIcons(stage);
        stage.setTitle(config.demo() ? "Torrential (demo data)" : "Torrential");
        stage.setScene(scene);
        stage.show();
        if (args.stream().anyMatch(a -> a.startsWith("--screenshot=")) && config.demo()) {
            Platform.runLater(() -> window.selectRow(1));
            args.stream().filter(a -> a.startsWith("--screenshot-tab=")).findFirst()
                    .ifPresent(a -> window.selectTab(Integer.parseInt(a.substring("--screenshot-tab=".length()))));
        }

        args.stream().filter(a -> a.startsWith("--screenshot-prefs=")).findFirst().ifPresent(a -> Platform.runLater(() -> {
            int page = args.stream().filter(d -> d.startsWith("--prefs-page=")).findFirst()
                    .map(d -> Integer.parseInt(d.substring("--prefs-page=".length()))).orElse(0);
            javafx.scene.Node content = window.openPreferencesForScreenshot(page);
            PauseTransition wait = new PauseTransition(Duration.seconds(1.5));
            wait.setOnFinished(e -> {
                try {
                    writePng(content.snapshot(null, null), new File(a.substring("--screenshot-prefs=".length())));
                } catch (IOException ex) {
                    System.err.println("Could not save screenshot: " + ex);
                }
                Platform.exit();
            });
            wait.play();
        }));

        if (single) {
            try {
                instanceLink = InstanceLink.listen(INSTANCE_FILE, lines -> Platform.runLater(() -> receive(lines, stage)));
            } catch (IOException e) {
                System.err.println("Could not listen for links from a second launch: " + e);
            }
        }
        if (!links.isEmpty()) {
            presenter.addDropped(links.files(), String.join("\n", links.magnets()));
        }

        args.stream().filter(a -> a.startsWith("--add=")).map(a -> a.substring("--add=".length())).forEach(item -> {
            if (item.startsWith("magnet:")) {
                presenter.addMagnet(item);
            } else {
                presenter.addTorrentFile(Path.of(item));
            }
        });

        args.stream().filter(a -> a.startsWith("--screenshot=")).findFirst()
                .ifPresent(a -> scheduleScreenshot(scene, new File(a.substring("--screenshot=".length())),
                        args.stream().filter(d -> d.startsWith("--screenshot-delay=")).findFirst()
                                .map(d -> Double.parseDouble(d.substring("--screenshot-delay=".length()))).orElse(3.0)));
    }

    /** A later launch sent these: add them, then bring the window forward so the user sees what happened. */
    private void receive(List<String> lines, Stage stage) {
        LinkArgs.Links links = LinkArgs.fromLines(lines);
        if (!links.isEmpty()) {
            presenter.addDropped(links.files(), String.join("\n", links.magnets()));
        }
        stage.setIconified(false);
        stage.toFront();
        stage.requestFocus();
    }

    /** The title bar, taskbar and Alt+Tab each pick the size that suits them from this set. */
    private static void loadIcons(Stage stage) {
        for (int size : new int[] {16, 24, 32, 48, 64, 128, 256}) {
            try (java.io.InputStream in = TorrentialApp.class.getResourceAsStream("/icons/torrential-" + size + ".png")) {
                if (in != null) {
                    stage.getIcons().add(new javafx.scene.image.Image(in));
                }
            } catch (IOException e) {
                // An icon that cannot be read is not worth stopping the app for.
            }
        }
    }

    private TorrentService openBackend(AppConfig config) throws IOException {
        if (config.demo()) {
            FakeTorrentService fake = FakeTorrentService.withDemoData();
            ticker = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fake-ticker");
                t.setDaemon(true);
                return t;
            });
            ticker.scheduleAtFixedRate(() -> fake.tick(1_000), 1, 1, TimeUnit.SECONDS);
            return fake;
        }
        ManagerTorrentService real = new ManagerTorrentService(
                TorrentManager.open(config.dataDir(), EngineSettings.defaults(config.downloadDir())));
        backend = real;
        return real;
    }

    private static void scheduleScreenshot(Scene scene, File target, double delay) {
        PauseTransition wait = new PauseTransition(Duration.seconds(delay));
        wait.setOnFinished(e -> {
            try {
                writePng(scene.snapshot(null), target);
            } catch (IOException ex) {
                System.err.println("Could not save screenshot: " + ex);
            }
            Platform.exit();
        });
        wait.play();
    }

    private static void writePng(WritableImage image, File target) throws IOException {
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            image.getPixelReader().getPixels(0, y, w, 1, javafx.scene.image.PixelFormat.getIntArgbInstance(), row, 0, w);
            out.setRGB(0, y, w, 1, row, 0, w);
        }
        javax.imageio.ImageIO.write(out, "png", target);
    }

    @Override
    public void stop() {
        if (instanceLink != null) {
            instanceLink.close();
        }
        if (presenter != null) {
            presenter.close();
        }
        if (ticker != null) {
            ticker.shutdownNow();
        }
        if (backend != null) {
            try {
                backend.close();
            } catch (Exception e) {
                System.err.println("Engine did not close cleanly: " + e);
            }
        }
    }
}
