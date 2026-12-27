package com.vikasdubey.torrential.dht;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Joins the public DHT and prints what each well-known seed did. Opt-in: run with
 * {@code mvn test -Dtorrential.network=true}. It prints a report, and it fails only if no seed answered.
 */
@EnabledIfSystemProperty(named = "torrential.network", matches = "true")
class LiveBootstrapTest {

    @Test
    void joinsTheDhtAndReportsEachSeed() throws Exception {
        try (DhtNode dht = new DhtNode(0)) {
            dht.start();
            var results = dht.bootstrap(DhtNode.defaultBootstrapNodes());

            System.out.println("BOOTSTRAP REPORT");
            for (var result : results) {
                System.out.println("  " + result.seed() + "  resolved=" + result.resolved()
                        + "  answered=" + result.answered() + "  nodesLearned=" + result.nodesLearned());
            }
            System.out.println("  routing table: " + dht.routingTableSize() + " nodes");

            assertTrue(results.stream().anyMatch(DhtNode.SeedResult::answered), "no seed answered");
        }
    }
}
