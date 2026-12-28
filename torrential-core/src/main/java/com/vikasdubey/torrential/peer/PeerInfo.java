package com.vikasdubey.torrential.peer;

/**
 * One connected peer, as seen at one moment.
 *
 * @param address host and port
 * @param client a short, printable form of the client tag in the peer's ID
 * @param progress fraction of the pieces the peer has told us it has, from 0 to 1
 * @param downloadRate bytes per second we receive from it
 * @param uploadRate bytes per second we send to it
 */
public record PeerInfo(String address, String client, double progress, long downloadRate, long uploadRate) {

    /**
     * The "-XX1234-" tag most clients start their ID with, as "XX 1234". The ID comes from the peer,
     * so only letters and digits are ever shown.
     */
    public static String clientOf(PeerId id) {
        byte[] b = id.bytes();
        if (b[0] != '-' || b[7] != '-') {
            return "Unknown";
        }
        for (int i = 1; i < 7; i++) {
            if (b[i] > 'z' || !Character.isLetterOrDigit((char) b[i])) {
                return "Unknown";
            }
        }
        String tag = new String(b, 1, 6, java.nio.charset.StandardCharsets.US_ASCII);
        return tag.substring(0, 2) + " " + tag.substring(2);
    }
}
