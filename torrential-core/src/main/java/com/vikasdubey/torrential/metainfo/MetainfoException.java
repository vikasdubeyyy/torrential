package com.vikasdubey.torrential.metainfo;

/** Thrown when a torrent's structure or values are invalid. */
public final class MetainfoException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public MetainfoException(String message) {
        super(message);
    }
}
