package io.pokerplatform.engine.tournament;

/**
 * Virtual prize distribution entry for a finishing placement.
 */
public record Payout(int place, double percentage, long chips) {
}
