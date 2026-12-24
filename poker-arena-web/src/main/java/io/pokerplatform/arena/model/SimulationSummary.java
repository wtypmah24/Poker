package io.pokerplatform.arena.model;

import java.util.List;

public record SimulationSummary(
        String simulationId,
        String mode,
        long timestamp,
        long elapsedMillis,
        double handsPerSecond,
        int totalHandsPlayed,
        int totalTournamentsPlayed,
        int showdownsCount,
        double showdownPercent,
        long smallBlind,
        long bigBlind,
        long buyIn,
        String blindSpeed,
        long seed,
        List<BotSimulationStats> standings,
        List<String> chartLabels,
        String chartYAxisLabel,
        List<ChartSeries> chartSeries,
        List<CategoryStat> winningCategories,
        List<BigPotEntry> biggestPots,
        List<OpponentReadView> neuralReads,
        List<String> highlights
) {
    public record BotSimulationStats(
            String botId,
            String botName,
            String style,
            long startingBankroll,
            long endingBankroll,
            long invested,
            long finalChips,
            long netChips,
            double bbPer100,
            double roiPercent,
            int handsPlayed,
            int handsWon,
            double handWinPercent,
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
            String bestHandDescription,
            int tournamentsPlayed,
            int tournamentsWon,
            double tournamentWinPercent,
            int itmCount,
            double itmPercent,
            double avgFinishPlace,
            long biggestPotWon
    ) {
    }

    public record ChartSeries(
            String botId,
            String botName,
            String style,
            List<Long> values
    ) {
    }

    public record CategoryStat(
            String category,
            int count,
            double percent
    ) {
    }

    public record BigPotEntry(
            int handNumber,
            String winnerName,
            long potAmount,
            String handDescription
    ) {
    }

    public record OpponentReadView(
            String observerBotName,
            String opponentName,
            String archetype,
            int handsObserved,
            double vpipPercent,
            double pfrPercent,
            double flopFoldPercent,
            double trAggroPercent,
            double wtsdPercent
    ) {
    }
}