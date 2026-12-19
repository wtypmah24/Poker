package io.pokerplatform.engine.tournament;

/**
 * Single blind/ante level in a Sit & Go or Multi-Table Tournament structure.
 */
public record BlindLevel(
        int level,
        long smallBlind,
        long bigBlind,
        long ante,
        int durationSeconds
) {
    public BlindLevel {
        if (level < 1) {
            throw new IllegalArgumentException("level must be >= 1");
        }
        if (smallBlind <= 0 || bigBlind < smallBlind) {
            throw new IllegalArgumentException("Invalid blind values: " + smallBlind + "/" + bigBlind);
        }
        if (ante < 0) {
            throw new IllegalArgumentException("ante must not be negative");
        }
        if (durationSeconds <= 0) {
            throw new IllegalArgumentException("durationSeconds must be positive");
        }
    }
}
