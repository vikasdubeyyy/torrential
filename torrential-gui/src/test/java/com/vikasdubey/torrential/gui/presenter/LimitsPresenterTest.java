package com.vikasdubey.torrential.gui.presenter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import org.junit.jupiter.api.Test;

class LimitsPresenterTest {
    @Test
    void parsesKibPerSecondToBytes() {
        LimitsPresenter.Result r = LimitsPresenter.parse("500", " 64 ");
        assertTrue(r.ok());
        assertEquals(new BandwidthLimits(500 * 1024, 64 * 1024), r.limits());
    }

    @Test
    void blankAndZeroMeanUnlimited() {
        assertEquals(BandwidthLimits.UNLIMITED, LimitsPresenter.parse("", null).limits());
        assertEquals(BandwidthLimits.UNLIMITED, LimitsPresenter.parse("0", "0").limits());
    }

    @Test
    void rejectsGarbageAndNegatives() {
        LimitsPresenter.Result bad = LimitsPresenter.parse("abc", "");
        assertFalse(bad.ok());
        assertTrue(bad.error().startsWith("Download"));
        assertTrue(LimitsPresenter.parse("", "-5").error().startsWith("Upload"));
        assertFalse(LimitsPresenter.parse("99999999999999999999", "").ok());
    }

    @Test
    void fieldTextIsBlankWhenUnlimited() {
        assertEquals("", LimitsPresenter.toField(0));
        assertEquals("500", LimitsPresenter.toField(500 * 1024));
    }
}
