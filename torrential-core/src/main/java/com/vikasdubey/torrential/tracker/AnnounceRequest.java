package com.vikasdubey.torrential.tracker;

import com.vikasdubey.torrential.metainfo.Sha1Hash;
import com.vikasdubey.torrential.peer.PeerId;

/**
 * The parameters of an announce to a tracker.
 *
 * @param infoHash the torrent being announced
 * @param peerId our peer ID
 * @param port the port we accept peer connections on
 * @param uploaded total bytes uploaded so far
 * @param downloaded total bytes downloaded so far
 * @param left bytes still needed to complete the torrent
 * @param event the event to report, or {@link AnnounceEvent#NONE} for a periodic announce
 * @param numWant how many peers we would like back
 */
public record AnnounceRequest(
        Sha1Hash infoHash,
        PeerId peerId,
        int port,
        long uploaded,
        long downloaded,
        long left,
        AnnounceEvent event,
        int numWant) {

    public AnnounceRequest {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("port must be 1..65535: " + port);
        }
        if (uploaded < 0 || downloaded < 0 || left < 0) {
            throw new IllegalArgumentException("byte counts must not be negative");
        }
        if (numWant < 0) {
            throw new IllegalArgumentException("numWant must not be negative: " + numWant);
        }
    }
}
