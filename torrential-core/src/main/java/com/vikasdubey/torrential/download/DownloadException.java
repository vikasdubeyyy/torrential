package com.vikasdubey.torrential.download;

import java.io.IOException;

/**
 * A download failed because of what the peer did, or did not do: it choked us, sent bad data,
 * never sent what we needed, or ran past the deadline. Callers can retry with another peer.
 */
public final class DownloadException extends IOException {

    private static final long serialVersionUID = 1L;

    public DownloadException(String message) {
        super(message);
    }
}
