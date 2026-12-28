package io.pokerplatform.engine.stats;

import java.util.Objects;

/**
 * Aggregated preflop, showdown, and postflop street-by-street HUD statistics for a single player.
 * Implemented as a standard POJO (with legacy record-style accessors) for Android D8/Jackson compatibility.
 */
public final class HudStats {
    private final String playerId;
    private final String displayName;
    private final int handsPlayed;
    private final int handsWon;
    private final double handWinPercent;
    private final long netChips;
    private final double netBb;
    private final double bbPer100;
    private final double vpipPercent;
    private final double pfrPercent;
    private final double threeBetPercent;
    private final double aggressionFactor;
    private final double wtsdPercent;
    private final double wsdPercent;
    private final double wwsfPercent;
    private final double cbetFlopPercent;
    private final double foldToCbetFlopPercent;
    private final double flopAfqPercent;
    private final double turnAfqPercent;
    private final double riverAfqPercent;
    private final double foldToRiverBetPercent;
    private final int allInCount;
    private final long biggestPotWon;
    private final String bestHandDescription;

    public HudStats(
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
        this.playerId = playerId;
        this.displayName = displayName;
        this.handsPlayed = handsPlayed;
        this.handsWon = handsWon;
        this.handWinPercent = handWinPercent;
        this.netChips = netChips;
        this.netBb = netBb;
        this.bbPer100 = bbPer100;
        this.vpipPercent = vpipPercent;
        this.pfrPercent = pfrPercent;
        this.threeBetPercent = threeBetPercent;
        this.aggressionFactor = aggressionFactor;
        this.wtsdPercent = wtsdPercent;
        this.wsdPercent = wsdPercent;
        this.wwsfPercent = wwsfPercent;
        this.cbetFlopPercent = cbetFlopPercent;
        this.foldToCbetFlopPercent = foldToCbetFlopPercent;
        this.flopAfqPercent = flopAfqPercent;
        this.turnAfqPercent = turnAfqPercent;
        this.riverAfqPercent = riverAfqPercent;
        this.foldToRiverBetPercent = foldToRiverBetPercent;
        this.allInCount = allInCount;
        this.biggestPotWon = biggestPotWon;
        this.bestHandDescription = bestHandDescription;
    }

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

    // Standard JavaBean getters for Jackson/Android D8 compatibility
    public String getPlayerId() { return playerId; }
    public String getDisplayName() { return displayName; }
    public int getHandsPlayed() { return handsPlayed; }
    public int getHandsWon() { return handsWon; }
    public double getHandWinPercent() { return handWinPercent; }
    public long getNetChips() { return netChips; }
    public double getNetBb() { return netBb; }
    public double getBbPer100() { return bbPer100; }
    public double getVpipPercent() { return vpipPercent; }
    public double getPfrPercent() { return pfrPercent; }
    public double getThreeBetPercent() { return threeBetPercent; }
    public double getAggressionFactor() { return aggressionFactor; }
    public double getWtsdPercent() { return wtsdPercent; }
    public double getWsdPercent() { return wsdPercent; }
    public double getWwsfPercent() { return wwsfPercent; }
    public double getCbetFlopPercent() { return cbetFlopPercent; }
    public double getFoldToCbetFlopPercent() { return foldToCbetFlopPercent; }
    public double getFlopAfqPercent() { return flopAfqPercent; }
    public double getTurnAfqPercent() { return turnAfqPercent; }
    public double getRiverAfqPercent() { return riverAfqPercent; }
    public double getFoldToRiverBetPercent() { return foldToRiverBetPercent; }
    public int getAllInCount() { return allInCount; }
    public long getBiggestPotWon() { return biggestPotWon; }
    public String getBestHandDescription() { return bestHandDescription; }

    // Legacy record-style accessors preserved for existing callers
    public String playerId() { return playerId; }
    public String displayName() { return displayName; }
    public int handsPlayed() { return handsPlayed; }
    public int handsWon() { return handsWon; }
    public double handWinPercent() { return handWinPercent; }
    public long netChips() { return netChips; }
    public double netBb() { return netBb; }
    public double bbPer100() { return bbPer100; }
    public double vpipPercent() { return vpipPercent; }
    public double pfrPercent() { return pfrPercent; }
    public double threeBetPercent() { return threeBetPercent; }
    public double aggressionFactor() { return aggressionFactor; }
    public double wtsdPercent() { return wtsdPercent; }
    public double wsdPercent() { return wsdPercent; }
    public double wwsfPercent() { return wwsfPercent; }
    public double cbetFlopPercent() { return cbetFlopPercent; }
    public double foldToCbetFlopPercent() { return foldToCbetFlopPercent; }
    public double flopAfqPercent() { return flopAfqPercent; }
    public double turnAfqPercent() { return turnAfqPercent; }
    public double riverAfqPercent() { return riverAfqPercent; }
    public double foldToRiverBetPercent() { return foldToRiverBetPercent; }
    public int allInCount() { return allInCount; }
    public long biggestPotWon() { return biggestPotWon; }
    public String bestHandDescription() { return bestHandDescription; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof HudStats that)) return false;
        return handsPlayed == that.handsPlayed
                && handsWon == that.handsWon
                && Double.compare(that.handWinPercent, handWinPercent) == 0
                && netChips == that.netChips
                && Double.compare(that.netBb, netBb) == 0
                && Double.compare(that.bbPer100, bbPer100) == 0
                && Double.compare(that.vpipPercent, vpipPercent) == 0
                && Double.compare(that.pfrPercent, pfrPercent) == 0
                && Double.compare(that.threeBetPercent, threeBetPercent) == 0
                && Double.compare(that.aggressionFactor, aggressionFactor) == 0
                && Double.compare(that.wtsdPercent, wtsdPercent) == 0
                && Double.compare(that.wsdPercent, wsdPercent) == 0
                && Double.compare(that.wwsfPercent, wwsfPercent) == 0
                && Double.compare(that.cbetFlopPercent, cbetFlopPercent) == 0
                && Double.compare(that.foldToCbetFlopPercent, foldToCbetFlopPercent) == 0
                && Double.compare(that.flopAfqPercent, flopAfqPercent) == 0
                && Double.compare(that.turnAfqPercent, turnAfqPercent) == 0
                && Double.compare(that.riverAfqPercent, riverAfqPercent) == 0
                && Double.compare(that.foldToRiverBetPercent, foldToRiverBetPercent) == 0
                && allInCount == that.allInCount
                && biggestPotWon == that.biggestPotWon
                && Objects.equals(playerId, that.playerId)
                && Objects.equals(displayName, that.displayName)
                && Objects.equals(bestHandDescription, that.bestHandDescription);
    }

    @Override
    public int hashCode() {
        return Objects.hash(playerId, displayName, handsPlayed, handsWon, netChips, allInCount, biggestPotWon);
    }

    @Override
    public String toString() {
        return "HudStats{playerId='" + playerId + "', displayName='" + displayName + "', handsPlayed=" + handsPlayed + '}';
    }
}
