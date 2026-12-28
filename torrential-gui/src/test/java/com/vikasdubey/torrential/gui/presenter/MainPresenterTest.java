package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import com.vikasdubey.torrential.gui.service.FakeTorrentService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MainPresenterTest {
    private FakeTorrentService service;
    private MainPresenter presenter;
    private final List<String> errors = new ArrayList<>();
    private ViewState state;

    @BeforeEach
    void setUp() {
        service = FakeTorrentService.withDemoData();
        presenter = new MainPresenter(service, errors::add);
        presenter.start(s -> state = s);
    }

    @Test
    void removingHandsTheSlowPartToTheBackgroundExecutor() {
        List<Runnable> queued = new ArrayList<>();
        MainPresenter later = new MainPresenter(service, errors::add, queued::add);
        later.start(s -> state = s);
        later.select(java.util.Set.of("demo-1"));

        later.removeSelected(true);
        assertEquals(4, state.rows().size(), "nothing is removed on the calling thread");

        queued.forEach(Runnable::run);
        assertEquals(3, state.rows().size());
        assertTrue(errors.isEmpty(), errors.toString());
        later.close();
    }

    private TorrentRow row(String id) {
        return state.rows().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void firstStateListsAllTorrentsWithNothingSelected() {
        assertEquals(4, state.rows().size());
        assertTrue(state.selectedIds().isEmpty());
        assertFalse(state.canPause());
        assertFalse(state.canResume());
        assertFalse(state.canRemove());
        assertEquals("4 torrents, 2 downloading, 1 seeding", state.summaryText());
        assertTrue(state.details().files().isEmpty());
    }

    private int count(StatusFilter f) {
        return state.filters().stream().filter(c -> c.filter() == f).findFirst().orElseThrow().count();
    }

    @Test
    void sidebarCountsEveryTorrentWhateverTheFilter() {
        assertEquals(4, count(StatusFilter.ALL));
        assertEquals(2, count(StatusFilter.DOWNLOADING));
        assertEquals(1, count(StatusFilter.SEEDING));
        assertEquals(1, count(StatusFilter.PAUSED));
        presenter.setFilter(StatusFilter.SEEDING);
        assertEquals(4, count(StatusFilter.ALL));
        assertEquals(2, count(StatusFilter.DOWNLOADING));
    }

    @Test
    void aFilterNarrowsTheRowsAndIsReportedBack() {
        presenter.setFilter(StatusFilter.DOWNLOADING);
        assertEquals(StatusFilter.DOWNLOADING, state.filter());
        assertEquals(List.of("demo-1", "demo-2"), state.rows().stream().map(TorrentRow::id).toList());
        presenter.setFilter(StatusFilter.ALL);
        assertEquals(4, state.rows().size());
    }

    @Test
    void theNameBoxMatchesAnywhereInTheNameIgnoringCase() {
        presenter.setNameFilter("  BUNNY ");
        assertEquals(List.of("demo-2"), state.rows().stream().map(TorrentRow::id).toList());
        presenter.setNameFilter("");
        assertEquals(4, state.rows().size());
    }

    @Test
    void aSelectionHiddenByTheFilterIsDroppedSoButtonsDoNotActOnIt() {
        presenter.select(Set.of("demo-4"));
        assertTrue(state.canResume());
        presenter.setFilter(StatusFilter.SEEDING);
        assertTrue(state.selectedIds().isEmpty());
        assertFalse(state.canResume());
        assertFalse(state.canRemove());
    }

    @Test
    void summaryUsesSingularForOneTorrent() {
        presenter.select(Set.of("demo-2", "demo-3", "demo-4"));
        presenter.removeSelected(false);
        assertTrue(state.summaryText().startsWith("1 torrent, "), state.summaryText());
        presenter.select(Set.of("demo-1"));
        presenter.removeSelected(false);
        assertTrue(state.summaryText().startsWith("0 torrents, "), state.summaryText());
    }

    @Test
    void buttonsFollowSelection() {
        presenter.select(Set.of("demo-1"));
        assertTrue(state.canPause());
        assertFalse(state.canResume());
        assertTrue(state.canRemove());

        presenter.select(Set.of("demo-4"));
        assertFalse(state.canPause());
        assertTrue(state.canResume());

        presenter.select(Set.of("demo-1", "demo-4"));
        assertTrue(state.canPause());
        assertTrue(state.canResume());
    }

    @Test
    void pauseAndResumeApplyOnlyToTorrentsWhereTheyMakeSense() {
        presenter.select(Set.of("demo-1", "demo-4"));
        presenter.pauseSelected();
        assertEquals("Paused", row("demo-1").stateText());
        assertEquals("Paused", row("demo-4").stateText());
        presenter.resumeSelected();
        assertEquals("Downloading", row("demo-1").stateText());
        assertEquals("Downloading", row("demo-4").stateText());
        assertTrue(errors.isEmpty());
    }

    @Test
    void removingSelectionClearsItAndDisablesButtons() {
        presenter.select(Set.of("demo-2"));
        presenter.removeSelected(false);
        assertEquals(3, state.rows().size());
        assertTrue(state.selectedIds().isEmpty());
        assertFalse(state.canRemove());
    }

    @Test
    void singleSelectionShowsDetails() {
        presenter.select(Set.of("demo-2"));
        assertEquals(3, state.details().files().size());
        assertFalse(state.details().peers().isEmpty());
        assertEquals(2, state.details().trackers().size());
        presenter.select(Set.of("demo-1", "demo-2"));
        assertTrue(state.details().files().isEmpty());
    }

    @Test
    void updatesFlowThroughWithFormattedRatesAndEta() {
        double before = row("demo-1").progress();
        service.tick(10_000);
        assertTrue(row("demo-1").progress() > before);
        assertEquals("1.7 MiB/s", row("demo-1").downSpeed());
        assertEquals("-", row("demo-3").downSpeed());
        assertEquals("", row("demo-3").eta());
        assertFalse(row("demo-1").eta().isEmpty());
        assertEquals("2.3 MiB/s", state.downSpeedText());
    }

    @Test
    void addMagnetReportsProblemsToTheErrorSink() {
        presenter.addMagnet("  ");
        presenter.addMagnet("not a magnet");
        assertEquals(2, errors.size());
        presenter.addMagnet("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=X");
        assertEquals(2, errors.size());
        assertEquals(5, state.rows().size());
        assertEquals("Fetching metadata", row("0123456789abcdef0123456789abcdef01234567").stateText());
    }

    @Test
    void applyLimitsValidatesThenPushesToService() {
        assertEquals("Download limit must be a whole number of KiB/s", presenter.applyLimits("x", ""));
        assertEquals(BandwidthLimits.UNLIMITED, presenter.limits());
        assertNull(presenter.applyLimits("200", "50"));
        assertEquals(new BandwidthLimits(200 * 1024, 50 * 1024), presenter.limits());
    }

    @Test
    void closeStopsUpdates() {
        presenter.close();
        int rows = state.rows().size();
        service.remove("demo-1", false);
        assertEquals(rows, state.rows().size());
    }
}
