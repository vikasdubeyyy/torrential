package com.vikasdubey.torrential.tracker;

/** The optional {@code event} parameter of an announce. */
public enum AnnounceEvent {

    /** A regular periodic announce. Sends no {@code event} parameter. */
    NONE(null),
    STARTED("started"),
    STOPPED("stopped"),
    COMPLETED("completed");

    private final String wireName;

    AnnounceEvent(String wireName) {
        this.wireName = wireName;
    }

    /** The value sent as the {@code event} parameter, or {@code null} for {@link #NONE}. */
    String wireName() {
        return wireName;
    }
}
