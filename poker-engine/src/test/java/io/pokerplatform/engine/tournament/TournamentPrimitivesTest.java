package io.pokerplatform.engine.tournament;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TournamentPrimitivesTest {

    @Test
    void prizeStructureDistributesExactTotalPool() {
        for (int players : new int[]{2, 4, 6, 9, 12, 20}) {
            long pool = players * 1000L;
            List<Payout> payouts = PrizeStructure.calculate(players, pool);
            assertFalse(payouts.isEmpty());
            long distributed = payouts.stream().mapToLong(Payout::chips).sum();
            assertEquals(pool, distributed);
        }
    }

    @Test
    void tableBalancerBalancesUnevenTablesAndBreaksExcessTables() {
        // 6 vs 3 -> should move 1 (6->5, 3->4) or break if fits in maxSeats=6? 9 players fits on 2 tables of 6 -> balance!
        TableBalancer.BalancePlan balance = TableBalancer.plan(List.of(
                new TableBalancer.TableLoad("t1", 6, 6, false),
                new TableBalancer.TableLoad("t2", 3, 6, false)
        ), 6);
        assertTrue(balance.tablesToBreak().isEmpty());
        assertEquals(1, balance.moves().size());
        assertEquals("t1", balance.moves().get(0).fromTableId());
        assertEquals("t2", balance.moves().get(0).toTableId());

        // 3 + 3 on 6-max -> fits onto 1 final table -> break!
        TableBalancer.BalancePlan breakPlan = TableBalancer.plan(List.of(
                new TableBalancer.TableLoad("t1", 3, 6, false),
                new TableBalancer.TableLoad("t2", 3, 6, false)
        ), 6);
        assertEquals(1, breakPlan.tablesToBreak().size());
    }
}
