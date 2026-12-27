package com.vikasdubey.torrential.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LoggingTest {

    private static final Logger LOG = Logger.getLogger("com.vikasdubey.torrential.cli.test");

    @AfterEach
    void restoreDefaultRouting() {
        Logging.configure(false, System.err);
    }

    @Test
    void normalRunShowsProgressButNotPerPeerDetail() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Logging.configure(false, new PrintStream(bytes, true, StandardCharsets.UTF_8));

        LOG.info("found 3 peers");
        LOG.fine("peer 10.0.0.1:6881 failed: connection reset");

        String out = bytes.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("INFO") && out.contains("found 3 peers"), out);
        assertFalse(out.contains("10.0.0.1"), out);
    }

    @Test
    void verboseRunAlsoShowsPerPeerDetail() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Logging.configure(true, new PrintStream(bytes, true, StandardCharsets.UTF_8));

        LOG.fine("peer 10.0.0.1:6881 failed: connection reset");

        String out = bytes.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("FINE") && out.contains("10.0.0.1:6881 failed"), out);
    }
}
