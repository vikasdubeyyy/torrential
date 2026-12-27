package com.vikasdubey.torrential.gui.presenter;

import com.vikasdubey.torrential.gui.service.BandwidthLimits;
import java.util.Optional;

/** Parses and formats the bandwidth-limits dialog. Fields are KiB/s; blank or 0 means unlimited. */
public final class LimitsPresenter {
    private static final long MAX_KIB = Long.MAX_VALUE / 1024;

    private LimitsPresenter() {
    }

    public static String toField(long bytesPerSecond) {
        return bytesPerSecond <= 0 ? "" : Long.toString(bytesPerSecond / 1024);
    }

    /** Validates both fields; the result carries either the limits or the message to show. */
    public static Result parse(String downText, String upText) {
        Optional<Long> down = parseField(downText);
        if (down.isEmpty()) {
            return new Result(null, "Download limit must be a whole number of KiB/s");
        }
        Optional<Long> up = parseField(upText);
        if (up.isEmpty()) {
            return new Result(null, "Upload limit must be a whole number of KiB/s");
        }
        return new Result(new BandwidthLimits(down.get() * 1024, up.get() * 1024), null);
    }

    private static Optional<Long> parseField(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return Optional.of(0L);
        }
        try {
            long v = Long.parseLong(t);
            return v < 0 || v > MAX_KIB ? Optional.empty() : Optional.of(v);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Either limits or an error message, never both. */
    public record Result(BandwidthLimits limits, String error) {
        public boolean ok() {
            return error == null;
        }
    }
}
