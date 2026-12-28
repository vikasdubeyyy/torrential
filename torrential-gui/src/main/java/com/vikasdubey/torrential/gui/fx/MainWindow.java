package com.vikasdubey.torrential.gui.fx;

import com.vikasdubey.torrential.gui.config.AppPrefs;
import com.vikasdubey.torrential.gui.link.LinkHandler;
import com.vikasdubey.torrential.gui.presenter.DetailsRows;
import com.vikasdubey.torrential.gui.presenter.ExitPrompt;
import com.vikasdubey.torrential.gui.presenter.FilterCount;
import com.vikasdubey.torrential.gui.presenter.MainPresenter;
import com.vikasdubey.torrential.gui.presenter.PreferencesPresenter;
import com.vikasdubey.torrential.gui.presenter.SettingsPresenter;
import com.vikasdubey.torrential.gui.presenter.StatusFilter;
import com.vikasdubey.torrential.gui.presenter.TorrentRow;
import com.vikasdubey.torrential.gui.presenter.ViewState;
import com.vikasdubey.torrential.gui.service.TorrentService;
import java.io.File;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableView;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.ToolBar;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

/** Builds the main window in code and wires it to a {@link MainPresenter}. All real logic is in the presenter. */
public final class MainWindow {
    private final Stage stage;
    private final MainPresenter presenter;
    private final SettingsPresenter settings;
    private final AppPrefs prefs;
    private final ThemeManager themes;
    private final LinkHandler links;
    private final PreferencesPresenter preferencesPresenter;
    private ViewState lastState;
    private final BorderPane root = new BorderPane();
    private final TableView<TorrentRow> table = new TableView<>();
    private final ObservableList<TorrentRow> rows = FXCollections.observableArrayList();
    private final Button pause = new Button("Pause");
    private final Button resume = new Button("Resume");
    private final Button remove = new Button("Remove");
    private final Label summary = new Label();
    private final Label down = new Label();
    private final Label up = new Label();
    private final DetailsPane details = new DetailsPane();
    private final ListView<FilterCount> filters = new ListView<>();
    private final TextField search = new TextField();
    private final MenuItem menuResume = new MenuItem("Resume");
    private final MenuItem menuPause = new MenuItem("Pause");
    private final MenuItem menuFolder = new MenuItem("Open folder");
    private final MenuItem menuHash = new MenuItem("Copy info hash");
    private final MenuItem menuMagnet = new MenuItem("Copy magnet link");
    private final MenuItem menuRemove = new MenuItem("Remove\u2026");
    private boolean refreshing;

    public MainWindow(Stage stage, TorrentService service, SettingsPresenter settings, AppPrefs prefs,
                      ThemeManager themes, LinkHandler links) {
        this.stage = stage;
        this.prefs = prefs;
        this.themes = themes;
        this.links = links;
        this.preferencesPresenter = new PreferencesPresenter(service, settings);
        this.settings = settings;
        this.presenter = new MainPresenter(service, msg -> Platform.runLater(() -> showError(msg)),
                task -> Thread.ofVirtual().start(task));
        buildTable();
        root.setTop(buildToolbar());
        SplitPane split = new SplitPane(table, details.node());
        split.setOrientation(javafx.geometry.Orientation.VERTICAL);
        split.setDividerPositions(0.6);
        root.setCenter(split);
        root.setLeft(buildSidebar());
        buildContextMenu();
        stage.setOnCloseRequest(this::confirmExit);
        enableDrops();
        root.setBottom(buildStatusBar());
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (!refreshing) {
                presenter.select(selectedIds());
            }
        });
        presenter.start(state -> Platform.runLater(() -> render(state)));
    }

    public javafx.scene.Parent root() {
        return root;
    }

    /** Selects a table row, as a click would. Used by the screenshot option. */
    public void selectRow(int index) {
        table.getSelectionModel().select(index);
    }

    /** Opens the preferences window without blocking and returns its content. Used by the screenshot option. */
    public javafx.scene.Node openPreferencesForScreenshot(int page) {
        PreferencesDialog dialog = new PreferencesDialog(stage, preferencesPresenter, prefs, themes, links);
        javafx.scene.Node content = dialog.showForScreenshot();
        dialog.selectPage(page);
        return content;
    }

    /** Shows a details tab by position (0 General, 1 Files, 2 Peers, 3 Trackers). Used by the screenshot option. */
    public void selectTab(int index) {
        details.select(index);
    }

    public MainPresenter presenter() {
        return presenter;
    }

    private ToolBar buildToolbar() {
        Button addFile = new Button("Add .torrent\u2026");
        addFile.setOnAction(e -> chooseTorrent());
        Button addMagnet = new Button("Add magnet\u2026");
        addMagnet.setOnAction(e -> askMagnet());
        pause.setOnAction(e -> presenter.pauseSelected());
        resume.setOnAction(e -> presenter.resumeSelected());
        remove.setOnAction(e -> confirmRemove());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button limits = new Button("Speed limits\u2026");
        limits.setOnAction(e -> new LimitsDialog(stage, presenter).showAndWait(themes));
        Button preferences = new Button("Preferences\u2026");
        preferences.setOnAction(e -> new PreferencesDialog(stage, preferencesPresenter, prefs, themes, links).showAndWait());
        search.setPromptText("Filter by name");
        search.setPrefColumnCount(16);
        search.textProperty().addListener((o, a, b) -> presenter.setNameFilter(b));
        return new ToolBar(addFile, addMagnet, new javafx.scene.control.Separator(javafx.geometry.Orientation.VERTICAL),
                pause, resume, remove, spacer, search, buildSkinsMenu(), limits, preferences);
    }

    /** Right-click menu for the selected torrents. Which items work is set in {@link #render}. */
    private void buildContextMenu() {
        menuResume.setOnAction(e -> presenter.resumeSelected());
        menuPause.setOnAction(e -> presenter.pauseSelected());
        menuFolder.setOnAction(e -> selectedId().flatMap(presenter::saveFolder).ifPresent(this::openFolder));
        menuHash.setOnAction(e -> selectedId().ifPresent(this::copyToClipboard));
        menuMagnet.setOnAction(e -> selectedId().flatMap(presenter::magnetLink).ifPresent(this::copyToClipboard));
        menuRemove.setOnAction(e -> confirmRemove());
        table.setContextMenu(new ContextMenu(menuResume, menuPause, new SeparatorMenuItem(), menuFolder, menuHash,
                menuMagnet, new SeparatorMenuItem(), menuRemove));
        table.setRowFactory(tv -> {
            TableRow<TorrentRow> row = new TableRow<>();
            row.setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !row.isEmpty()) {
                    presenter.activate(row.getItem().id(), prefs.doubleClick()).ifPresent(this::openFolder);
                }
            });
            return row;
        });
    }

    /** Lets .torrent files and magnet links be dropped anywhere on the window. */
    private void enableDrops() {
        root.setOnDragOver(e -> {
            if (MainPresenter.acceptsDrop(droppedFiles(e.getDragboard()), droppedText(e.getDragboard()))) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        root.setOnDragDropped(e -> {
            int tried = presenter.addDropped(droppedFiles(e.getDragboard()), droppedText(e.getDragboard()));
            e.setDropCompleted(tried > 0);
            e.consume();
        });
    }

    private static java.util.List<java.nio.file.Path> droppedFiles(Dragboard board) {
        return board.hasFiles() ? board.getFiles().stream().map(File::toPath).toList() : java.util.List.of();
    }

    private static String droppedText(Dragboard board) {
        return board.hasString() ? board.getString() : board.hasUrl() ? board.getUrl() : null;
    }

    private Optional<String> selectedId() {
        return selectedIds().stream().findFirst();
    }

    private void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void openFolder(java.nio.file.Path folder) {
        try {
            java.awt.Desktop.getDesktop().open(folder.toFile());
        } catch (java.io.IOException | RuntimeException e) {
            showError("Could not open " + folder + ": " + e.getMessage());
        }
    }

    /** The status rows with live counts. Picking one narrows the table; the counts always cover every torrent. */
    private Node buildSidebar() {
        filters.setPrefWidth(180);
        filters.setMinWidth(150);
        filters.setCellFactory(lv -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(FilterCount item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.text());
                // Empty cells below the last row would otherwise show as stripes that look like items.
                setStyle(empty ? "-fx-background-color: transparent;" : "");
            }
        });
        filters.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (!refreshing && b != null) {
                presenter.setFilter(b.filter());
            }
        });
        return filters;
    }

    /** A "Skins" menu with one radio item per theme. Picking one restyles the window at once and is remembered. */
    private javafx.scene.control.MenuButton buildSkinsMenu() {
        javafx.scene.control.MenuButton button = new javafx.scene.control.MenuButton("Skins");
        javafx.scene.control.ToggleGroup group = new javafx.scene.control.ToggleGroup();
        for (Theme theme : Theme.values()) {
            javafx.scene.control.RadioMenuItem item = new javafx.scene.control.RadioMenuItem(theme.label());
            item.setToggleGroup(group);
            item.setSelected(theme == themes.current());
            item.setOnAction(e -> themes.set(theme));
            button.getItems().add(item);
        }
        return button;
    }

    private HBox buildStatusBar() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bar = new HBox(16, summary, spacer, down, up);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(4, 10, 4, 10));
        bar.setStyle("-fx-border-color: -fx-box-border transparent transparent transparent;");
        return bar;
    }

    private void buildTable() {
        table.setItems(rows);
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("No torrents here. Add a .torrent file or a magnet link, or pick another row on the left."));
        table.getColumns().add(textColumn("Name", 280, TorrentRow::name));
        table.getColumns().add(numberColumn("Size", 80, TorrentRow::totalBytes, TorrentRow::size));
        table.getColumns().add(progressColumn());
        table.getColumns().add(textColumn("State", 130, TorrentRow::stateText));
        table.getColumns().add(numberColumn("Seeds", 60, r -> r.seedCount(), r -> Integer.toString(r.seedCount())));
        table.getColumns().add(numberColumn("Peers", 60, r -> r.peerCount(), r -> Integer.toString(r.peerCount())));
        table.getColumns().add(numberColumn("Down", 90, TorrentRow::downRate, TorrentRow::downSpeed));
        table.getColumns().add(numberColumn("Up", 90, TorrentRow::upRate, TorrentRow::upSpeed));
        table.getColumns().add(numberColumn("ETA", 80, TorrentRow::etaKey, TorrentRow::eta));
    }

    /** A column that shows the row's text but sorts by a number, so sizes and speeds order by value. */
    private static TableColumn<TorrentRow, Number> numberColumn(String title, double width,
                                                                 java.util.function.ToLongFunction<TorrentRow> key,
                                                                 Function<TorrentRow, String> text) {
        TableColumn<TorrentRow, Number> c = new TableColumn<>(title);
        c.setPrefWidth(width);
        c.setCellValueFactory(cd -> new javafx.beans.property.ReadOnlyObjectWrapper<>(key.applyAsLong(cd.getValue())));
        c.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Number item, boolean empty) {
                super.updateItem(item, empty);
                TorrentRow row = empty || getTableRow() == null ? null : getTableRow().getItem();
                setText(row == null ? null : text.apply(row));
            }
        });
        return c;
    }

    private static TableColumn<TorrentRow, String> textColumn(String title, double width, Function<TorrentRow, String> f) {
        TableColumn<TorrentRow, String> c = new TableColumn<>(title);
        c.setPrefWidth(width);
        c.setCellValueFactory(cd -> new javafx.beans.property.ReadOnlyStringWrapper(f.apply(cd.getValue())));
        return c;
    }

    private static TableColumn<TorrentRow, TorrentRow> progressColumn() {
        TableColumn<TorrentRow, TorrentRow> c = new TableColumn<>("Progress");
        c.setPrefWidth(160);
        c.setComparator(java.util.Comparator.comparingDouble(TorrentRow::progress));
        c.setCellValueFactory(cd -> new javafx.beans.property.ReadOnlyObjectWrapper<>(cd.getValue()));
        c.setCellFactory(col -> new TableCell<>() {
            private final ProgressBar bar = new ProgressBar();
            private final Label text = new Label();
            private final javafx.scene.layout.StackPane box = new javafx.scene.layout.StackPane(bar, text);

            {
                bar.setMaxWidth(Double.MAX_VALUE);
                box.setAlignment(Pos.CENTER);
                text.setStyle("-fx-font-size: 11px;");
            }

            @Override
            protected void updateItem(TorrentRow row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) {
                    setGraphic(null);
                } else {
                    bar.setProgress(row.progress());
                    bar.prefWidthProperty().bind(widthProperty().subtract(12));
                    text.setText(row.progressText());
                    setGraphic(box);
                }
            }
        });
        return c;
    }

    private Set<String> selectedIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (TorrentRow r : table.getSelectionModel().getSelectedItems()) {
            if (r != null) {
                ids.add(r.id());
            }
        }
        return ids;
    }

    /** Applies a state to the widgets. Runs on the FX thread. */
    private void render(ViewState state) {
        lastState = state;
        refreshing = true;
        try {
            // The table is the source of truth for the selection. A state built just before the user's last click
            // can reach us after it, and restoring that older selection would undo Ctrl+A or a click.
            Set<String> keep = selectedIds();
            filters.getItems().setAll(state.filters());
            filters.getSelectionModel().select(state.filter().ordinal());
            rows.setAll(state.rows());
            table.getSelectionModel().clearSelection();
            for (int i = 0; i < rows.size(); i++) {
                if (keep.contains(rows.get(i).id())) {
                    table.getSelectionModel().select(i);
                }
            }
        } finally {
            refreshing = false;
        }
        boolean single = state.selectedIds().size() == 1;
        menuResume.setDisable(!state.canResume());
        menuPause.setDisable(!state.canPause());
        menuRemove.setDisable(!state.canRemove());
        menuFolder.setDisable(!single);
        menuHash.setDisable(!single);
        menuMagnet.setDisable(!single || state.selectedIds().stream().findFirst()
                .flatMap(presenter::magnetLink).isEmpty());
        pause.setDisable(!state.canPause());
        resume.setDisable(!state.canResume());
        remove.setDisable(!state.canRemove());
        summary.setText(state.summaryText());
        down.setText("\u2193 " + state.downSpeedText());
        up.setText("\u2191 " + state.upSpeedText());
        details.show(state.details());
    }

    private void chooseTorrent() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Add torrent");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Torrent files", "*.torrent"));
        File file = chooser.showOpenDialog(stage);
        if (file != null) {
            presenter.addTorrentFile(file.toPath());
        }
    }

    private void askMagnet() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.initOwner(stage);
        dialog.setTitle("Add magnet link");
        dialog.setHeaderText("Paste a magnet link");
        dialog.getEditor().setPromptText("magnet:?xt=urn:btih:\u2026");
        dialog.getEditor().setPrefColumnCount(40);
        themes.style(dialog);
        dialog.showAndWait().ifPresent(presenter::addMagnet);
    }

    /** Asks before the window closes, unless the user turned that off. Cancelling keeps the app open. */
    private void confirmExit(javafx.stage.WindowEvent event) {
        if (!prefs.confirmExit()) {
            return;
        }
        int running = lastState == null ? 0 : lastState.filters().stream()
                .filter(f -> f.filter() == StatusFilter.RUNNING).mapToInt(FilterCount::count).sum();
        ButtonType exit = new ButtonType("Exit", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        javafx.scene.control.CheckBox never = new javafx.scene.control.CheckBox("Don't ask me again");
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, null, exit, ButtonType.CANCEL);
        alert.initOwner(stage);
        alert.setTitle("Exit Torrential");
        alert.setHeaderText(ExitPrompt.message(running));
        alert.getDialogPane().setContent(never);
        themes.style(alert);
        Optional<ButtonType> choice = alert.showAndWait();
        if (choice.isEmpty() || choice.get() != exit) {
            event.consume();
        } else if (never.isSelected()) {
            prefs.setConfirmExit(false);
        }
    }

    private void confirmRemove() {
        if (!prefs.confirmRemove()) {
            presenter.removeSelected(false);
            return;
        }
        ButtonType keep = new ButtonType("Remove torrent");
        ButtonType delete = new ButtonType("Remove and delete files");
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "Remove the selected torrents?", keep, delete, ButtonType.CANCEL);
        alert.initOwner(stage);
        alert.setHeaderText(null);
        themes.style(alert);
        Optional<ButtonType> choice = alert.showAndWait();
        if (choice.isPresent() && choice.get() != ButtonType.CANCEL) {
            presenter.removeSelected(choice.get() == delete);
        }
    }

    private void showError(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
        alert.initOwner(stage);
        alert.setHeaderText(null);
        themes.style(alert);
        alert.show();
    }

    /** Files / Peers / Trackers tabs. */
    private static final class DetailsPane {
        private final TreeTableView<DetailsRows.FileNode> files = new TreeTableView<>();
        private final TableView<DetailsRows.PeerRow> peers = new TableView<>();
        private final TableView<DetailsRows.TrackerRow> trackers = new TableView<>();
        private final HBox general = new HBox(48);
        private final TabPane tabs = new TabPane();

        DetailsPane() {
            files.getColumns().add(treeCol("Name", 340, DetailsRows.FileNode::name));
            files.getColumns().add(treeCol("Size", 90, DetailsRows.FileNode::size));
            files.getColumns().add(treeCol("Progress", 90, DetailsRows.FileNode::progressText));
            files.getColumns().add(treeCol("Remaining", 90, DetailsRows.FileNode::remaining));
            files.setShowRoot(false);
            files.setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
            peers.getColumns().add(col("Address", 180, DetailsRows.PeerRow::address));
            peers.getColumns().add(col("Client", 160, DetailsRows.PeerRow::client));
            peers.getColumns().add(col("Progress", 90, DetailsRows.PeerRow::progress));
            peers.getColumns().add(col("Down", 90, DetailsRows.PeerRow::downSpeed));
            peers.getColumns().add(col("Up", 90, DetailsRows.PeerRow::upSpeed));
            trackers.getColumns().add(col("URL", 380, DetailsRows.TrackerRow::url));
            trackers.getColumns().add(col("Status", 140, DetailsRows.TrackerRow::status));
            trackers.getColumns().add(col("Seeds", 70, DetailsRows.TrackerRow::seeds));
            trackers.getColumns().add(col("Peers", 70, DetailsRows.TrackerRow::peers));
            files.setPlaceholder(new Label("Select a single torrent to see its files."));
            for (TableView<?> t : java.util.List.of(peers, trackers)) {
                t.setPlaceholder(new Label(
                        "Nothing to show: select a single torrent. The engine does not report peers or trackers yet."));
            }
            general.setPadding(new Insets(14));
            javafx.scene.control.ScrollPane generalScroll = new javafx.scene.control.ScrollPane(general);
            generalScroll.setFitToWidth(true);
            tabs.getTabs().addAll(tab("General", generalScroll), tab("Files", files), tab("Peers", peers),
                    tab("Trackers", trackers));
            tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        }

        Node node() {
            return tabs;
        }

        void select(int index) {
            tabs.getSelectionModel().select(index);
        }

        void show(DetailsRows rows) {
            files.setRoot(treeRoot(rows.fileTree()));
            peers.getItems().setAll(rows.peers());
            trackers.getItems().setAll(rows.trackers());
            showGeneral(rows.general());
        }

        /** One column per group (Transfer, Swarm, Information), each line a muted label and its value. */
        private void showGeneral(java.util.List<DetailsRows.InfoRow> lines) {
            general.getChildren().clear();
            if (lines.isEmpty()) {
                general.getChildren().add(new Label("Select a single torrent to see its details."));
                return;
            }
            java.util.Map<String, java.util.List<DetailsRows.InfoRow>> groups = new java.util.LinkedHashMap<>();
            for (DetailsRows.InfoRow line : lines) {
                groups.computeIfAbsent(line.group(), k -> new java.util.ArrayList<>()).add(line);
            }
            groups.forEach((name, rows) -> {
                javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
                grid.setHgap(14);
                grid.setVgap(6);
                Label header = new Label(name.toUpperCase(java.util.Locale.ROOT));
                header.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: -fx-mid-text-color;");
                grid.add(header, 0, 0, 2, 1);
                int r = 1;
                for (DetailsRows.InfoRow line : rows) {
                    Label label = new Label(line.label());
                    label.setStyle("-fx-text-fill: -fx-mid-text-color;");
                    Label value = new Label(line.value());
                    value.setMaxWidth(420);
                    value.setTooltip(new javafx.scene.control.Tooltip(line.value()));
                    grid.addRow(r++, label, value);
                }
                general.getChildren().add(grid);
            });
        }

        private static TreeItem<DetailsRows.FileNode> treeRoot(java.util.List<DetailsRows.FileNode> nodes) {
            TreeItem<DetailsRows.FileNode> root = new TreeItem<>();
            root.setExpanded(true);
            addAll(root, nodes);
            return root;
        }

        private static void addAll(TreeItem<DetailsRows.FileNode> parent, java.util.List<DetailsRows.FileNode> nodes) {
            for (DetailsRows.FileNode n : nodes) {
                TreeItem<DetailsRows.FileNode> item = new TreeItem<>(n);
                item.setExpanded(true);
                parent.getChildren().add(item);
                addAll(item, n.children());
            }
        }

        private static TreeTableColumn<DetailsRows.FileNode, String> treeCol(String title, double width,
                                                                              Function<DetailsRows.FileNode, String> f) {
            TreeTableColumn<DetailsRows.FileNode, String> c = new TreeTableColumn<>(title);
            c.setPrefWidth(width);
            c.setCellValueFactory(cd -> new javafx.beans.property.ReadOnlyStringWrapper(f.apply(cd.getValue().getValue())));
            return c;
        }

        private static Tab tab(String title, Node content) {
            return new Tab(title, content);
        }

        private static <T> TableColumn<T, String> col(String title, double width, Function<T, String> f) {
            TableColumn<T, String> c = new TableColumn<>(title);
            c.setPrefWidth(width);
            c.setCellValueFactory(cd -> new javafx.beans.property.ReadOnlyStringWrapper(f.apply(cd.getValue())));
            return c;
        }
    }
}
