package io.pokerplatform.arena.model;

import java.util.List;

public final class ArenaModels {
    private ArenaModels() {
    }

    public static final class BotProfile {
        private final String id;
        private final String name;
        private final String type;
        private final double tightness;
        private final double aggression;
        private final double bluffFrequency;
        private long bankroll;
        private long initialBankroll;
        private long handsPlayed;
        private long handsWon;
        private long tournamentsPlayed;
        private long tournamentsWon;
        private long itmCount;
        private long totalNetChips;

        public BotProfile(
                String id,
                String name,
                String type,
                long bankroll,
                double tightness,
                double aggression,
                double bluffFrequency
        ) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.bankroll = bankroll;
            this.initialBankroll = bankroll;
            this.tightness = tightness;
            this.aggression = aggression;
            this.bluffFrequency = bluffFrequency;
        }

        public synchronized String id() {
            return id;
        }

        public synchronized String name() {
            return name;
        }

        public synchronized String type() {
            return type;
        }

        public synchronized double tightness() {
            return tightness;
        }

        public synchronized double aggression() {
            return aggression;
        }

        public synchronized double bluffFrequency() {
            return bluffFrequency;
        }

        public synchronized long bankroll() {
            return bankroll;
        }

        public synchronized void addBankroll(long amount) {
            this.bankroll += amount;
            this.initialBankroll += amount;
        }

        public synchronized void recordSimulation(
                long netChips,
                long hands,
                long wonHands,
                long tourneys,
                long wonTourneys,
                long itm
        ) {
            this.bankroll = Math.max(0L, this.bankroll + netChips);
            this.totalNetChips += netChips;
            this.handsPlayed += hands;
            this.handsWon += wonHands;
            this.tournamentsPlayed += tourneys;
            this.tournamentsWon += wonTourneys;
            this.itmCount += itm;
        }

        public synchronized BotView toView() {
            double handWinPct = handsPlayed == 0 ? 0.0 : (handsWon * 100.0) / handsPlayed;
            double sngWinPct = tournamentsPlayed == 0 ? 0.0 : (tournamentsWon * 100.0) / tournamentsPlayed;
            return new BotView(
                    id, name, type, bankroll, initialBankroll,
                    tightness, aggression, bluffFrequency,
                    handsPlayed, handsWon, handWinPct,
                    tournamentsPlayed, tournamentsWon, sngWinPct,
                    itmCount, totalNetChips
            );
        }
    }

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

    public record BotTypeInfo(String type, String label, String style, String description) {
    }

    public record SimulationRequest(
            String mode,
            List<String> botIds,
            long smallBlind,
            long bigBlind,
            long startingStack,
            long buyIn,
            boolean autoRebuy,
            boolean useBotBankroll,
            int handCount,
            int tournamentCount,
            String blindSpeed,
            int handsPerLevel,
            long seed
    ) {
    }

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
    }
}