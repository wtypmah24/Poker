package io.pokerplatform.engine.game;

import java.util.List;

/**
 * A main or side pot containing matched chips and the IDs of players eligible to win it.
 */
public record Pot(long amount, List<String> eligiblePlayerIds) {
    public Pot {
        if (amount < 0) {
            throw new IllegalArgumentException("Pot amount must not be negative");
        }
        eligiblePlayerIds = List.copyOf(eligiblePlayerIds);
    }
}
