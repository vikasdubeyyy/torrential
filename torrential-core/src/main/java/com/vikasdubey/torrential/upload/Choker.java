package com.vikasdubey.torrential.upload;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToLongFunction;

/**
 * Chooses which interested peers get to download from us in a choking round.
 *
 * <p>Tit-for-tat: the peers that gave us the most data recently get the regular slots. Peers
 * that gave us nothing share the rest, and the one that waited longest goes first. One more
 * slot rotates through the remaining peers, so a newcomer with nothing to offer still gets a
 * chance to download.
 */
final class Choker {

    /** Peers unchoked for reciprocity, not counting the optimistic slot. */
    static final int REGULAR_SLOTS = 4;

    /** The optimistic slot moves every three rounds, which is 30 seconds with 10-second rounds. */
    static final int OPTIMISTIC_EVERY_ROUNDS = 3;

    private Choker() {}

    /**
     * @param interested peers that want data from us
     * @param score bytes each peer gave us recently; higher is better
     * @param lastUnchokedRound the round each peer was last unchoked; older is better on ties
     * @param round the current round number
     * @return the peers to unchoke. Everyone else is choked.
     */
    static <T> Set<T> choose(List<T> interested, ToLongFunction<T> score, ToLongFunction<T> lastUnchokedRound,
            long round) {
        List<T> ranked = new ArrayList<>(interested);
        ranked.sort(Comparator.comparingLong(score).reversed().thenComparingLong(lastUnchokedRound));

        int regular = Math.min(REGULAR_SLOTS, ranked.size());
        Set<T> chosen = new LinkedHashSet<>(ranked.subList(0, regular));

        List<T> rest = ranked.subList(regular, ranked.size());
        if (!rest.isEmpty()) {
            chosen.add(rest.get((int) ((round / OPTIMISTIC_EVERY_ROUNDS) % rest.size())));
        }
        return chosen;
    }
}
