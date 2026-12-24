package io.pokerplatform.engine.stats;

/**
 * Aggregated preflop, showdown, and postflop street-by-street HUD statistics for a single player.
 */
public record HudStats(
        String playerId,
        String displayName,
        int handsPlayed,
        int handsWon,
        double handWinPercent,
        long netChips,
        double netBb,
        double bbPer100,
        double vpipPercent,
        double pfrPercent,
        double threeBetPercent,
        double aggressionFactor,
        double wtsdPercent,
        double wsdPercent,
        double wwsfPercent,
        double cbetFlopPercent,
        double foldToCbetFlopPercent,
        double flopAfqPercent,
        double turnAfqPercent,
        double riverAfqPercent,
        double foldToRiverBetPercent,
        int allInCount,
        long biggestPotWon,
        String bestHandDescription
) {
    public static HudStats empty(String playerId, String displayName) {
        return new HudStats(
                playerId, displayName,
                0, 0, 0.0,
                0L, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0,
                0.0, 0.0,
                0.0, 0.0, 0.0, 0.0,
                0, 0L, "—"
        );
    }
}
