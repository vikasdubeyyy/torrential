package com.vikasdubey.torrential.gui.presenter;

/** A sidebar row: a status filter and how many torrents match it right now. */
public record FilterCount(StatusFilter filter, int count) {
    /** Text for the row, for example {@code Downloading (2)}. */
    public String text() {
        return filter.label() + " (" + count + ")";
    }
}
