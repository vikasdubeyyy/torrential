package com.vikasdubey.torrential.metainfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

final class Fixtures {

    static final String DEBIAN_NAME = "debian-13.7.0-amd64-netinst.iso";

    private Fixtures() {}

    /** Loads a file from src/test/resources/torrents. */
    static byte[] torrent(String fileName) {
        String resource = "/torrents/" + fileName;
        try (InputStream in = Fixtures.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing test resource " + resource);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
