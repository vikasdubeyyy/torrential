package com.vikasdubey.torrential.cli;

import java.io.PrintStream;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Sends the engine's log messages to the console, one line each. */
final class Logging {

    private static final String ENGINE_PACKAGE = "com.vikasdubey.torrential";

    private Logging() {}

    /**
     * Routes engine logging to {@code err}. Normal progress and failures that end something
     * (a tracker or DHT pass giving up) show by default. {@code verbose} adds the per-peer and
     * per-attempt detail that explains why a single connection failed.
     */
    static void configure(boolean verbose, PrintStream err) {
        Logger engine = Logger.getLogger(ENGINE_PACKAGE);
        for (Handler existing : engine.getHandlers()) {
            engine.removeHandler(existing);
        }
        engine.addHandler(new ConsoleHandler(err));
        engine.setUseParentHandlers(false);
        engine.setLevel(verbose ? Level.FINE : Level.INFO);
    }

    private static final class ConsoleHandler extends Handler {

        private final PrintStream out;

        ConsoleHandler(PrintStream out) {
            this.out = out;
            setFormatter(new OneLine());
        }

        @Override
        public void publish(LogRecord record) {
            if (isLoggable(record)) {
                out.print(getFormatter().format(record));
                out.flush();
            }
        }

        @Override
        public void flush() {
            out.flush();
        }

        @Override
        public void close() {
            out.flush();
        }
    }

    /** Time, level, and message on one line, for example {@code 14:02:11 INFO    found 42 peers}. */
    private static final class OneLine extends Formatter {

        @Override
        public String format(LogRecord record) {
            return String.format("%1$tT %2$-7s %3$s%n", record.getMillis(), record.getLevel(), formatMessage(record));
        }
    }
}
