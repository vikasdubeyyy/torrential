package com.vikasdubey.torrential.tracker;

import java.io.IOException;

/**
 * Talks to a tracker. Implementations block until the tracker answers, so callers
 * should run them on a virtual thread.
 *
 * <p>Network failures throw {@link IOException}. A tracker that refuses the announce, or
 * sends a malformed reply, throws {@link TrackerException}.
 */
public interface TrackerClient {

    AnnounceResponse announce(AnnounceRequest request) throws IOException;
}
