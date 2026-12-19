package io.pokerplatform.engine.game;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PotCalculatorTest {

    @Test
    void calculatesMainAndMultipleSidePotsWithDeadMoney() {
        List<PotCalculator.Contribution> contribs = List.of(
                new PotCalculator.Contribution("folded", 50, true),
                new PotCalculator.Contribution("shortAllIn", 100, false),
                new PotCalculator.Contribution("midAllIn", 300, false),
                new PotCalculator.Contribution("big1", 700, false),
                new PotCalculator.Contribution("big2", 700, false)
        );

        List<Pot> pots = PotCalculator.calculate(contribs);
        assertEquals(3, pots.size());

        // Main pot: 50 (dead) + 100*4 = 450
        assertEquals(450, pots.get(0).amount());
        assertEquals(List.of("shortAllIn", "midAllIn", "big1", "big2"), pots.get(0).eligiblePlayerIds());

        // Side pot 1: (300-100)*3 = 600
        assertEquals(600, pots.get(1).amount());
        assertEquals(List.of("midAllIn", "big1", "big2"), pots.get(1).eligiblePlayerIds());

        // Side pot 2: (700-300)*2 = 800
        assertEquals(800, pots.get(2).amount());
        assertEquals(List.of("big1", "big2"), pots.get(2).eligiblePlayerIds());

        long sum = pots.stream().mapToLong(Pot::amount).sum();
        assertEquals(1850, sum);
    }

    @Test
    void mergesLevelsWithIdenticalEligiblePlayers() {
        List<PotCalculator.Contribution> contribs = List.of(
                new PotCalculator.Contribution("folded1", 100, true),
                new PotCalculator.Contribution("p1", 500, false),
                new PotCalculator.Contribution("p2", 500, false)
        );
        List<Pot> pots = PotCalculator.calculate(contribs);
        assertEquals(1, pots.size());
        assertEquals(1100, pots.get(0).amount());
    }
}
