package com.vikasdubey.torrential.gui.service;

/** A request to the service failed in a way the user should be told about. */
public class TorrentServiceException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public TorrentServiceException(String message) {
        super(message);
    }

    public TorrentServiceException(String message, Throwable cause) {
        super(message, cause);
    }
}
