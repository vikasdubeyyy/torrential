package com.vikasdubey.torrential.tracker;

/** The tracker refused the request, or its reply could not be understood. */
public final class TrackerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TrackerException(String message) {
        super(message);
    }
}
