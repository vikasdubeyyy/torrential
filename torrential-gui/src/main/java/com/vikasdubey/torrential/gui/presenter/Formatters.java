package com.vikasdubey.torrential.gui.presenter;

import java.util.Locale;

/** Text formatting shared by the views. Pure functions so they can be unit-tested. */
public final class Formatters {
    private static final String[] UNITS = {"B", "KiB", "MiB", "GiB", "TiB"};

    private Formatters() {
    }

    public static String bytes(long bytes) {
        double v = bytes;
        int unit = 0;
        while (v >= 1024 && unit < UNITS.length - 1) {
            v /= 1024;
            unit++;
        }
        return unit == 0 ? bytes + " B" : String.format(Locale.ROOT, "%.1f %s", v, UNITS[unit]);
    }

    /** Bytes per second, with a dash when idle so a table of idle torrents stays quiet. */
    public static String rate(long bytesPerSecond) {
        return bytesPerSecond <= 0 ? "-" : bytes(bytesPerSecond) + "/s";
    }

    public static String percent(double fraction) {
        return String.format(Locale.ROOT, "%.1f%%", fraction * 100);
    }

    /** Remaining time, or an infinity sign when unknown (negative). */
    public static String eta(long seconds) {
        if (seconds < 0) {
            return "\u221e";
        }
        long d = seconds / 86_400;
        long h = seconds % 86_400 / 3_600;
        long m = seconds % 3_600 / 60;
        long s = seconds % 60;
        if (d > 0) {
            return d + "d " + h + "h";
        }
        if (h > 0) {
            return h + "h " + String.format(Locale.ROOT, "%02d", m) + "m";
        }
        if (m > 0) {
            return m + "m " + String.format(Locale.ROOT, "%02d", s) + "s";
        }
        return s + "s";
    }
}
