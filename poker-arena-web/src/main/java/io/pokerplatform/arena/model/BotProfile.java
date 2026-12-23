package io.pokerplatform.arena.model;

/**
 * Thread-safe mutable entity representing a bot in the arena pool and its cumulative performance.
 */
public final class BotProfile {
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

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String type() {
        return type;
    }

    public double tightness() {
        return tightness;
    }

    public double aggression() {
        return aggression;
    }

    public double bluffFrequency() {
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