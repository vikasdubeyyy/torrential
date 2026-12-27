package com.vikasdubey.torrential.gui.presenter;

import java.util.List;
import java.util.Set;

/**
 * Everything the main window needs to draw itself; replaced wholesale on each change. {@code rows} are the
 * torrents that pass the current filter; {@code filters} count every torrent, so the sidebar shows what each
 * row would reveal.
 */
public record ViewState(List<TorrentRow> rows, Set<String> selectedIds, boolean canPause, boolean canResume,
                        boolean canRemove, String downSpeedText, String upSpeedText, String summaryText,
                        DetailsRows details, List<FilterCount> filters, StatusFilter filter) {
}
