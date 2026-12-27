package com.vikasdubey.torrential.bencode;

/** Thrown when input is not valid bencode. The message includes the byte offset of the problem. */
public final class BencodeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public BencodeException(String message) {
        super(message);
    }
}
