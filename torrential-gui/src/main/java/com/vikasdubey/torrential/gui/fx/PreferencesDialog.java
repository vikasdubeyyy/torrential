package com.vikasdubey.torrential.gui.fx;

import com.vikasdubey.torrential.gui.config.AppPrefs;
import com.vikasdubey.torrential.gui.link.LinkHandler;
import com.vikasdubey.torrential.gui.presenter.LimitsPresenter;
import com.vikasdubey.torrential.gui.presenter.PreferencesPresenter;
import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import com.vikasdubey.torrential.gui.service.EngineOptions;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;

/**
 * Everything the user can set, in three pages: General (how the window looks and behaves), Downloads (folders, queue,
 * seeding) and Network (port, connections, DHT, speed limits). OK and Apply save; Cancel puts the skin back. Engine
 * choices are validated by {@link PreferencesPresenter}, which names the field that is wrong.
 */
final class PreferencesDialog {
    private final Dialog<Void> dialog = new Dialog<>();
    private final Stage owner;
    private final ThemeManager themes;
    private final Theme originalTheme;
    private final LinkHandler links;
    private final Label linkStatus = new Label();
    private final Button linkRegister = new Button("Register\u2026");
    private final Button linkRemove = new Button("Unregister");
    private final Button linkChoose = new Button("Choose in Windows\u2026");

    private final ComboBox<Theme> skin = new ComboBox<>();
    private final CheckBox confirmExit = new CheckBox("Ask before closing the window");
    private final CheckBox confirmRemove = new CheckBox("Ask before removing torrents");
    private final ComboBox<AppPrefs.DoubleClick> doubleClick = new ComboBox<>();

    private final TextField downloadFolder = new TextField();
    private final TextField dataFolder = new TextField();
    private final TextField activeDownloads = new TextField();
    private final CheckBox seedAfter = new CheckBox("Keep sharing a torrent after it finishes downloading");

    private final TextField port = new TextField();
    private final TextField connections = new TextField();
    private final CheckBox dht = new CheckBox("Find peers through the DHT (no tracker needed)");
    private final TextField downLimit = new TextField();
    private final TextField upLimit = new TextField();

    private final Label error = new Label();

    PreferencesDialog(Stage owner, PreferencesPresenter presenter, AppPrefs prefs, ThemeManager themes,
                      LinkHandler links) {
        this.owner = owner;
        this.links = links;
        this.themes = themes;
        this.originalTheme = themes.current();
        load(presenter, prefs);

        Map<String, Node> pages = new LinkedHashMap<>();
        pages.put("General", generalPage());
        pages.put("Downloads", downloadsPage());
        pages.put("Network", networkPage());

        ListView<String> list = new ListView<>();
        list.getItems().addAll(pages.keySet());
        list.setPrefWidth(130);
        list.setMinWidth(110);
        StackPane stack = new StackPane();
        list.getSelectionModel().selectedItemProperty().addListener((o, a, name) -> {
            stack.getChildren().setAll(pages.get(name));
        });
        list.getSelectionModel().selectFirst();
        pageList = list;

        error.setStyle("-fx-text-fill: #e5604f;");
        error.setWrapText(true);
        VBox right = new VBox(10, stack, error);
        right.setPadding(new Insets(4, 0, 0, 14));
        HBox.setHgrow(right, Priority.ALWAYS);
        HBox body = new HBox(list, right);
        body.setPrefSize(640, 360);

        dialog.initOwner(owner);
        dialog.setTitle("Preferences");
        dialog.getDialogPane().setContent(body);
        ButtonType ok = ButtonType.OK;
        ButtonType apply = new ButtonType("Apply", ButtonBar.ButtonData.APPLY);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL, apply);
        dialog.getDialogPane().lookupButton(ok).addEventFilter(ActionEvent.ACTION, e -> {
            if (!save(presenter, prefs)) {
                e.consume();
            }
        });
        dialog.getDialogPane().lookupButton(apply).addEventFilter(ActionEvent.ACTION, e -> {
            save(presenter, prefs);
            e.consume();
        });
        dialog.setOnHidden(e -> {
            // Cancel (or the window's close button) undoes any skin tried in the box but never saved.
            if (themes.current() != Theme.fromId(prefs.theme())) {
                themes.preview(Theme.fromId(prefs.theme()));
            }
        });
    }

    private ListView<String> pageList;

    void selectPage(int index) {
        pageList.getSelectionModel().select(index);
    }

    private void load(PreferencesPresenter presenter, AppPrefs prefs) {
        skin.getItems().addAll(Theme.values());
        skin.setValue(themes.current());
        skin.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(Theme t) {
                return t == null ? "" : t.label();
            }

            @Override
            public Theme fromString(String s) {
                return null;
            }
        });
        // Try a skin as soon as it is picked, so the choice is judged on the real window.
        skin.valueProperty().addListener((o, a, t) -> {
            if (t != null) {
                themes.preview(t);
                dialog.getDialogPane().getStylesheets().clear();
                t.stylesheet().ifPresent(css -> dialog.getDialogPane().getStylesheets().add(css));
            }
        });
        confirmExit.setSelected(prefs.confirmExit());
        confirmRemove.setSelected(prefs.confirmRemove());
        doubleClick.getItems().addAll(AppPrefs.DoubleClick.values());
        doubleClick.setValue(prefs.doubleClick());
        doubleClick.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(AppPrefs.DoubleClick d) {
                return d == null ? "" : d.label();
            }

            @Override
            public AppPrefs.DoubleClick fromString(String s) {
                return null;
            }
        });

        downloadFolder.setText(presenter.folders().downloadDirText());
        dataFolder.setText(presenter.folders().dataDirText());
        EngineOptions o = presenter.options();
        activeDownloads.setText(Integer.toString(o.maxActiveDownloads()));
        seedAfter.setSelected(o.seedAfterDownload());
        port.setText(Integer.toString(o.listenPort()));
        connections.setText(Integer.toString(o.maxConnectionsPerTorrent()));
        dht.setSelected(o.enableDht());
        BandwidthLimits l = presenter.limits();
        downLimit.setText(LimitsPresenter.toField(l.maxDownBytesPerSecond()));
        upLimit.setText(LimitsPresenter.toField(l.maxUpBytesPerSecond()));
    }

    /** Validates and saves everything. Returns false, with the problem shown, when nothing could be saved. */
    private boolean save(PreferencesPresenter presenter, AppPrefs prefs) {
        PreferencesPresenter.Outcome outcome = presenter.apply(new PreferencesPresenter.Entries(
                downloadFolder.getText(), dataFolder.getText(), downLimit.getText(), upLimit.getText(), port.getText(),
                connections.getText(), activeDownloads.getText(), seedAfter.isSelected(), dht.isSelected()));
        if (!outcome.ok()) {
            error.setText(outcome.error());
            return false;
        }
        error.setText("");
        themes.set(skin.getValue());
        prefs.setConfirmExit(confirmExit.isSelected());
        prefs.setConfirmRemove(confirmRemove.isSelected());
        prefs.setDoubleClick(doubleClick.getValue());
        if (outcome.restartNeeded()) {
            Alert note = new Alert(Alert.AlertType.INFORMATION,
                    "The port, DHT and data folder choices take effect the next time Torrential starts.", ButtonType.OK);
            note.initOwner(owner);
            note.setHeaderText(null);
            themes.style(note);
            note.show();
        }
        return true;
    }

    /** Shows where the link registration stands, and enables the buttons that make sense for it. */
    private void refreshLinkState() {
        LinkHandler.Status status = links.status();
        linkRegister.setDisable(status != LinkHandler.Status.NOT_REGISTERED);
        linkChoose.setDisable(status != LinkHandler.Status.AVAILABLE);
        linkRemove.setDisable(status != LinkHandler.Status.REGISTERED && status != LinkHandler.Status.AVAILABLE);
        linkStatus.setText(switch (status) {
            case REGISTERED -> "Windows opens magnet links with Torrential.";
            case AVAILABLE -> "Torrential is in Windows' list, but it is not chosen yet. Click \"Choose in Windows\", "
                    + "then pick Torrential for MAGNET (and .torrent) in Default apps.";
            case NOT_REGISTERED -> "Not registered. Magnet links open whichever program Windows has chosen.";
            case UNSUPPORTED -> "Not available here. It needs Windows, and either the packaged Torrential.exe or scripts\\torrential.cmd.";
        });
        linkStatus.setWrapText(true);
        linkStatus.setMaxWidth(420);
    }

    private void registerLinks() {
        Alert ask = new Alert(Alert.AlertType.CONFIRMATION,
                "This adds Torrential to Windows' list of programs that can open magnet links and .torrent files, for your "
                        + "account only. Nothing changes until you pick Torrential in Windows' Default apps page, which opens "
                        + "next. The program that opens them now (qBittorrent, for example) stays as it is until then. "
                        + "You can undo this from this window.\n\nContinue?", ButtonType.YES, ButtonType.NO);
        ask.initOwner(owner);
        ask.setHeaderText("Offer Torrential for magnet links?");
        themes.style(ask);
        if (ask.showAndWait().filter(b -> b == ButtonType.YES).isEmpty()) {
            return;
        }
        try {
            links.register();
        } catch (java.io.IOException ex) {
            error.setText("Could not register: " + ex.getMessage());
            refreshLinkState();
            return;
        }
        refreshLinkState();
        openDefaultApps();
    }

    /** Opens Windows Settings on Torrential's own list of choices. */
    private void openDefaultApps() {
        try {
            java.awt.Desktop.getDesktop().browse(java.net.URI.create(LinkHandler.DEFAULT_APPS_URI));
        } catch (java.io.IOException | RuntimeException ex) {
            error.setText("Open Windows Settings, Apps, Default apps, and choose Torrential for MAGNET. (" + ex.getMessage() + ")");
        }
    }

    private void unregisterLinks() {
        try {
            links.unregister();
        } catch (java.io.IOException ex) {
            error.setText("Could not remove the registration: " + ex.getMessage());
        }
        refreshLinkState();
    }

    private Node generalPage() {
        GridPane grid = grid();
        grid.addRow(0, new Label("Skin:"), skin);
        grid.add(confirmExit, 1, 1);
        grid.add(confirmRemove, 1, 2);
        grid.addRow(3, new Label("On double-click:"), doubleClick);
        grid.add(note("Pause or resume opens the folder instead once a torrent has finished."), 1, 4);
        grid.addRow(5, new Label("Links and files:"), linkStatus);
        grid.add(new HBox(8, linkRegister, linkChoose, linkRemove), 1, 6);
        linkRegister.setOnAction(e -> registerLinks());
        linkChoose.setOnAction(e -> {
            openDefaultApps();
            refreshLinkState();
        });
        linkRemove.setOnAction(e -> unregisterLinks());
        refreshLinkState();
        return grid;
    }

    private Node downloadsPage() {
        GridPane grid = grid();
        grid.addRow(0, new Label("Download folder:"), downloadFolder, browse(downloadFolder));
        grid.addRow(1, new Label("Data folder:"), dataFolder, browse(dataFolder));
        grid.add(note("The data folder holds the torrent list and resume data. A change applies on the next start."), 1, 2, 2, 1);
        grid.addRow(3, new Label("Downloads at once:"), activeDownloads);
        grid.add(note("The rest wait in the queue. 0 means no limit."), 1, 4, 2, 1);
        grid.add(seedAfter, 1, 5, 2, 1);
        downloadFolder.setPrefColumnCount(30);
        dataFolder.setPrefColumnCount(30);
        activeDownloads.setPrefColumnCount(6);
        return grid;
    }

    private Node networkPage() {
        GridPane grid = grid();
        grid.addRow(0, new Label("Incoming port:"), port);
        grid.add(note("Open this port on your router for more peers. 0 picks a free port at each start. Applies on the next start."), 1, 1, 2, 1);
        grid.addRow(2, new Label("Connections per torrent:"), connections);
        grid.add(dht, 1, 3, 2, 1);
        grid.add(note("The DHT choice applies on the next start."), 1, 4, 2, 1);
        grid.addRow(5, new Label("Download limit (KiB/s):"), downLimit);
        grid.addRow(6, new Label("Upload limit (KiB/s):"), upLimit);
        grid.add(note("Leave a limit empty for no limit. These apply to all torrents together."), 1, 7, 2, 1);
        port.setPrefColumnCount(6);
        connections.setPrefColumnCount(6);
        downLimit.setPrefColumnCount(8);
        upLimit.setPrefColumnCount(8);
        return grid;
    }

    private static GridPane grid() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        // Room for the longest label in a wide (monospace) skin, so none is cut to "On double...".
        javafx.scene.layout.ColumnConstraints labels = new javafx.scene.layout.ColumnConstraints();
        labels.setMinWidth(170);
        grid.getColumnConstraints().add(labels);
        return grid;
    }

    private static Label note(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.setMaxWidth(420);
        l.setStyle("-fx-opacity: 0.7; -fx-font-size: 11px;");
        return l;
    }

    private Button browse(TextField target) {
        Button b = new Button("Browse…");
        b.setOnAction(e -> {
            DirectoryChooser chooser = new DirectoryChooser();
            File current = new File(target.getText());
            if (current.isDirectory()) {
                chooser.setInitialDirectory(current);
            }
            File chosen = chooser.showDialog(owner);
            if (chosen != null) {
                target.setText(chosen.getPath());
            }
        });
        return b;
    }

    /** Opens the dialog without blocking and returns its content, so the screenshot option can capture it. */
    javafx.scene.Node showForScreenshot() {
        themes.style(dialog);
        dialog.show();
        return dialog.getDialogPane();
    }

    void showAndWait() {
        themes.style(dialog);
        dialog.showAndWait();
    }
}
