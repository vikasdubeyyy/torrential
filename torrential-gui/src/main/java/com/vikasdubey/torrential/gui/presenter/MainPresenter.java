package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.config.AppPrefs;
import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import com.vikasdubey.torrential.gui.service.GeneralInfo;
import com.vikasdubey.torrential.gui.service.GlobalStatus;
import com.vikasdubey.torrential.gui.service.Snapshot;
import com.vikasdubey.torrential.gui.service.TorrentDetails;
import com.vikasdubey.torrential.gui.service.TorrentService;
import com.vikasdubey.torrential.gui.service.TorrentServiceException;
import com.vikasdubey.torrential.gui.service.TorrentState;
import com.vikasdubey.torrential.gui.service.TorrentStatus;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Logic behind the main window. Knows nothing about JavaFX: the view feeds it user actions and draws each
 * {@link ViewState} it publishes. Safe to call from any thread, but the view listener is invoked on whichever
 * thread caused the change, so the view must hop to its own thread.
 */
public final class MainPresenter implements AutoCloseable {
    private static final Pattern INFO_HASH = Pattern.compile("[0-9a-fA-F]{40}");

    private final TorrentService service;
    private final Consumer<String> errorSink;
    /** Runs actions that can take a while, so they do not freeze the window. */
    private final Executor background;
    private final Object lock = new Object();

    private Consumer<ViewState> listener = s -> { };
    private TorrentService.Subscription subscription;
    private Snapshot latest = new Snapshot(List.of(), new GlobalStatus(0, 0));
    private Set<String> selected = new LinkedHashSet<>();
    private StatusFilter filter = StatusFilter.ALL;
    private String nameFilter = "";

    /** @param errorSink receives a user-readable message whenever an action fails */
    public MainPresenter(TorrentService service, Consumer<String> errorSink) {
        this(service, errorSink, Runnable::run);
    }

    /** @param background runs removals, which wait for a torrent to stop and may delete large files */
    public MainPresenter(TorrentService service, Consumer<String> errorSink, Executor background) {
        this.service = service;
        this.errorSink = errorSink;
        this.background = background;
    }

    /** Starts listening to the service; the listener gets the first state right away. */
    public void start(Consumer<ViewState> listener) {
        this.listener = listener;
        subscription = service.subscribe(snapshot -> {
            ViewState state;
            synchronized (lock) {
                latest = snapshot;
                state = buildState();
            }
            listener.accept(state);
        });
    }

    @Override
    public void close() {
        if (subscription != null) {
            subscription.close();
        }
    }

    public void select(Set<String> ids) {
        ViewState state;
        synchronized (lock) {
            selected = new LinkedHashSet<>(ids);
            state = buildState();
        }
        listener.accept(state);
    }

    public void setFilter(StatusFilter value) {
        ViewState state;
        synchronized (lock) {
            filter = value;
            state = buildState();
        }
        listener.accept(state);
    }

    /** Shows only torrents whose name contains the text, ignoring case. Blank shows all. */
    public void setNameFilter(String text) {
        ViewState state;
        synchronized (lock) {
            nameFilter = text == null ? "" : text.trim().toLowerCase(java.util.Locale.ROOT);
            state = buildState();
        }
        listener.accept(state);
    }

    public void addTorrentFile(Path file) {
        run(() -> service.addTorrentFile(file));
    }

    public void addMagnet(String uri) {
        String trimmed = uri == null ? "" : uri.trim();
        if (trimmed.isEmpty()) {
            errorSink.accept("Paste a magnet link first");
            return;
        }
        run(() -> service.addMagnet(trimmed));
    }

    public void pauseSelected() {
        forEachSelected(s -> s.state().active(), service::pause);
    }

    public void resumeSelected() {
        forEachSelected(s -> !s.state().active(), service::resume);
    }

    public void removeSelected(boolean deleteFiles) {
        forEachSelected(s -> true, id -> background.execute(() -> run(() -> service.remove(id, deleteFiles))));
    }

    /**
     * What a double-click does. A finished torrent opens its folder, so the result is that folder for the view to
     * open. Anything still downloading toggles between paused and running. Empty when the view has nothing to open.
     */
    public Optional<Path> activate(String id) {
        return activate(id, AppPrefs.DoubleClick.TOGGLE);
    }

    /** As {@link #activate(String)}, for the double-click action the user chose. */
    public Optional<Path> activate(String id, AppPrefs.DoubleClick mode) {
        TorrentStatus status = find(id);
        if (status == null || mode == AppPrefs.DoubleClick.NOTHING) {
            return Optional.empty();
        }
        if (mode == AppPrefs.DoubleClick.OPEN_FOLDER || status.progress() >= 1) {
            return saveFolder(id);
        }
        if (status.state().active()) {
            run(() -> service.pause(id));
        } else {
            run(() -> service.resume(id));
        }
        return Optional.empty();
    }

    /** The folder a torrent is saved in, when the service knows it. */
    public Optional<Path> saveFolder(String id) {
        return service.details(id).map(TorrentDetails::general).map(GeneralInfo::savePath).map(Path::of);
    }

    /** A magnet link for the torrent, or empty when its id is not an info hash (as with the demo data). */
    public Optional<String> magnetLink(String id) {
        TorrentStatus status = find(id);
        if (status == null || !INFO_HASH.matcher(status.id()).matches()) {
            return Optional.empty();
        }
        return Optional.of("magnet:?xt=urn:btih:" + status.id().toLowerCase(java.util.Locale.ROOT)
                + "&dn=" + URLEncoder.encode(status.name(), StandardCharsets.UTF_8));
    }

    /**
     * Adds what was dropped on the window: every {@code .torrent} file, and every magnet link in the text.
     * Returns how many it tried to add. Dropping nothing usable tells the user what can be dropped.
     */
    public int addDropped(List<Path> files, String text) {
        int tried = 0;
        for (Path file : files) {
            if (isTorrentFile(file)) {
                run(() -> service.addTorrentFile(file));
                tried++;
            }
        }
        for (String magnet : magnets(text)) {
            run(() -> service.addMagnet(magnet));
            tried++;
        }
        if (tried == 0) {
            errorSink.accept("Drop .torrent files or magnet links to add them");
        }
        return tried;
    }

    /** True when a drag carries something {@link #addDropped} would add, so the window can show it will accept. */
    public static boolean acceptsDrop(List<Path> files, String text) {
        return files.stream().anyMatch(MainPresenter::isTorrentFile) || !magnets(text).isEmpty();
    }

    static boolean isTorrentFile(Path file) {
        Path name = file.getFileName();
        return name != null && name.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".torrent");
    }

    /** The magnet links in a block of text, one per whitespace-separated word. */
    static List<String> magnets(String text) {
        if (text == null) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        for (String word : text.trim().split("\\s+")) {
            if (word.toLowerCase(java.util.Locale.ROOT).startsWith("magnet:?")) {
                found.add(word);
            }
        }
        return found;
    }

    private TorrentStatus find(String id) {
        synchronized (lock) {
            return latest.torrents().stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
        }
    }

    public BandwidthLimits limits() {
        return service.limits();
    }

    /** Applies the dialog's text fields; returns the error message, or null when applied. */
    public String applyLimits(String downKiB, String upKiB) {
        LimitsPresenter.Result r = LimitsPresenter.parse(downKiB, upKiB);
        if (!r.ok()) {
            return r.error();
        }
        try {
            service.setLimits(r.limits());
            return null;
        } catch (TorrentServiceException e) {
            return e.getMessage();
        }
    }

    /** Selected torrents matching the filter, then the action for each id; one failure does not stop the rest. */
    private void forEachSelected(Predicate<TorrentStatus> applies, Consumer<String> action) {
        List<String> ids = new ArrayList<>();
        synchronized (lock) {
            for (TorrentStatus s : latest.torrents()) {
                if (selected.contains(s.id()) && applies.test(s)) {
                    ids.add(s.id());
                }
            }
        }
        for (String id : ids) {
            run(() -> action.accept(id));
        }
    }

    private void run(Runnable action) {
        try {
            action.run();
        } catch (TorrentServiceException e) {
            errorSink.accept(e.getMessage());
        }
    }

    private ViewState buildState() {
        List<TorrentStatus> visible = latest.torrents().stream()
                .filter(filter::matches)
                .filter(s -> s.name().toLowerCase(java.util.Locale.ROOT).contains(nameFilter))
                .toList();
        List<TorrentRow> rows = visible.stream().map(TorrentRow::of).toList();
        // Forget selected ids that are gone or filtered out, so buttons never act on rows the user cannot see.
        Set<String> alive = new LinkedHashSet<>();
        boolean canPause = false;
        boolean canResume = false;
        for (TorrentStatus s : visible) {
            if (selected.contains(s.id())) {
                alive.add(s.id());
                canPause |= s.state().active();
                canResume |= !s.state().active();
            }
        }
        selected = alive;
        DetailsRows details = DetailsRows.EMPTY;
        if (alive.size() == 1) {
            String only = alive.iterator().next();
            TorrentStatus status = visible.stream().filter(t -> t.id().equals(only)).findFirst().orElse(null);
            details = service.details(only).map(d -> DetailsRows.of(d, status)).orElse(DetailsRows.EMPTY);
        }
        List<FilterCount> counts = new ArrayList<>();
        for (StatusFilter f : StatusFilter.values()) {
            counts.add(new FilterCount(f, (int) latest.torrents().stream().filter(f::matches).count()));
        }
        long downloading = latest.torrents().stream().filter(s -> s.state() == TorrentState.DOWNLOADING).count();
        long seeding = latest.torrents().stream().filter(s -> s.state() == TorrentState.SEEDING).count();
        int total = latest.torrents().size();
        String summary = total + (total == 1 ? " torrent, " : " torrents, ") + downloading + " downloading, " + seeding + " seeding";
        return new ViewState(rows, Set.copyOf(alive), canPause, canResume, !alive.isEmpty(),
                Formatters.rate(latest.global().downRate()), Formatters.rate(latest.global().upRate()), summary, details,
                List.copyOf(counts), filter);
    }
}
