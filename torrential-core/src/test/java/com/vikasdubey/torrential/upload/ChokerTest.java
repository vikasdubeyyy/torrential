package com.vikasdubey.torrential.upload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ChokerTest {

    private static Set<String> choose(List<String> peers, Map<String, Long> scores,
            Map<String, Long> lastUnchoked, long round) {
        return Choker.choose(peers, scores::get, lastUnchoked::get, round);
    }

    private static Map<String, Long> zeroes(List<String> peers) {
        Map<String, Long> map = new HashMap<>();
        peers.forEach(p -> map.put(p, 0L));
        return map;
    }

    @Test
    void unchokesTheTopScorersAndOneOptimisticPeer() {
        List<String> peers = List.of("a", "b", "c", "d", "e", "f");
        Map<String, Long> scores = Map.of("a", 60L, "b", 50L, "c", 40L, "d", 30L, "e", 20L, "f", 10L);

        Set<String> chosen = choose(peers, scores, zeroes(peers), 0);

        assertEquals(Set.of("a", "b", "c", "d", "e"), chosen);
    }

    @Test
    void theOptimisticSlotMovesThroughTheRestOverTime() {
        List<String> peers = List.of("a", "b", "c", "d", "e", "f");
        Map<String, Long> scores = Map.of("a", 60L, "b", 50L, "c", 40L, "d", 30L, "e", 20L, "f", 10L);

        // The rest is [e, f]. The optimistic slot moves to f after three rounds.
        assertTrue(choose(peers, scores, zeroes(peers), 0).contains("e"));
        assertTrue(choose(peers, scores, zeroes(peers), 3).contains("f"));
        assertFalse(choose(peers, scores, zeroes(peers), 3).contains("e"));
    }

    @Test
    void theFifthPeerGetsTheOptimisticSlot() {
        List<String> peers = List.of("a", "b", "c", "d", "e");
        Set<String> chosen = choose(peers, zeroes(peers), zeroes(peers), 0);

        assertEquals(5, chosen.size());
    }

    @Test
    void fewerPeersThanSlotsUnchokesEveryone() {
        List<String> peers = List.of("a", "b");
        assertEquals(Set.of("a", "b"), choose(peers, zeroes(peers), zeroes(peers), 7));
    }

    @Test
    void noInterestedPeersMeansNothingIsUnchoked() {
        assertEquals(Set.of(), choose(List.of(), Map.of(), Map.of(), 0));
    }

    @Test
    void tiesGoToThePeerUnchokedLongestAgo() {
        List<String> peers = List.of("a", "b", "c", "d", "e", "f");
        Map<String, Long> lastUnchoked = new HashMap<>();
        lastUnchoked.put("a", 8L);
        lastUnchoked.put("b", 9L);
        lastUnchoked.put("c", 7L);
        lastUnchoked.put("d", 6L);
        lastUnchoked.put("e", -1L);   // never unchoked, so it is first in line
        lastUnchoked.put("f", 10L);

        Set<String> chosen = choose(peers, zeroes(peers), lastUnchoked, 0);

        // Order by wait: e, d, c, a, b, f. The first four are regular slots. Of the rest, [b, f],
        // round 0 gives the optimistic slot to b. So f, which was unchoked most recently, is left out.
        assertEquals(Set.of("a", "b", "c", "d", "e"), chosen);
    }
}
