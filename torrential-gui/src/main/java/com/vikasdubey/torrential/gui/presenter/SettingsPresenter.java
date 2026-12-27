package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.config.ConfigStore;
import com.vikasdubey.torrential.gui.service.TorrentService;
import com.vikasdubey.torrential.gui.service.TorrentServiceException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * The preferences dialog's logic. The download folder applies at once; the data folder is only remembered,
 * because the engine reads it when it opens, so it takes effect on the next start.
 */
public final class SettingsPresenter {
    private final TorrentService service;
    private final ConfigStore store;
    private final Path activeDataDir;

    public SettingsPresenter(TorrentService service, ConfigStore store, Path activeDataDir) {
        this.service = service;
        this.store = store;
        this.activeDataDir = activeDataDir;
    }

    public String downloadDirText() {
        return service.downloadDirectory().toString();
    }

    /** The data folder that will be used next start: the remembered one, else the one in use now. */
    public String dataDirText() {
        return store.dataDir().orElse(activeDataDir).toString();
    }

    /** Result of {@link #apply}: an error message, or success with a flag saying a restart is needed. */
    public record Outcome(String error, boolean restartNeeded) {
        public boolean ok() {
            return error == null;
        }
    }

    public Outcome apply(String downloadText, String dataText) {
        Path download;
        Path data;
        try {
            download = parseFolder(downloadText, "Download folder");
            data = parseFolder(dataText, "Data folder");
        } catch (IllegalArgumentException e) {
            return new Outcome(e.getMessage(), false);
        }
        try {
            if (!download.equals(service.downloadDirectory())) {
                service.setDownloadDirectory(download);
            }
        } catch (TorrentServiceException e) {
            return new Outcome(e.getMessage(), false);
        }
        if (!data.equals(store.dataDir().orElse(activeDataDir))) {
            store.setDataDir(data);
        }
        return new Outcome(null, !data.equals(activeDataDir));
    }

    private static Path parseFolder(String text, String label) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be empty");
        }
        Path p;
        try {
            p = Path.of(t);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException(label + " is not a valid path");
        }
        if (Files.exists(p) && !Files.isDirectory(p)) {
            throw new IllegalArgumentException(label + " is a file, not a folder");
        }
        return p;
    }
}
