package io.pokerplatform.arena.model;

public record BotView(
        String id,
        String name,
        String type,
        long bankroll,
        long initialBankroll,
        double tightness,
        double aggression,
        double bluffFrequency,
        long handsPlayed,
        long handsWon,
        double handWinPercent,
        long tournamentsPlayed,
        long tournamentsWon,
        double tournamentWinPercent,
        long itmCount,
        long totalNetChips
) {
}