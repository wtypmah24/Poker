package io.pokerplatform.engine.game;

import java.util.Objects;

/**
 * Authoritative description of legal actions available to the player whose turn it is to act.
 * Bet/raise bounds are expressed as total contribution on the current betting street ("bet/raise to X").
 * Implemented as a standard POJO (with legacy record-style accessors) for Android D8/Jackson compatibility.
 */
public final class LegalActions {
    private final boolean canFold;
    private final boolean canCheck;
    private final boolean canCall;
    private final long callAmount;
    private final long callToTotal;
    private final boolean canBet;
    private final long minBet;
    private final long maxBet;
    private final boolean canRaise;
    private final long minRaise;
    private final long maxRaise;
    private final boolean canAllIn;
    private final long allInToTotal;
    private final boolean isFullRaiseAllowed;

    public LegalActions(
            boolean canFold,
            boolean canCheck,
            boolean canCall,
            long callAmount,
            long callToTotal,
            boolean canBet,
            long minBet,
            long maxBet,
            boolean canRaise,
            long minRaise,
            long maxRaise,
            boolean canAllIn,
            long allInToTotal,
            boolean isFullRaiseAllowed
    ) {
        this.canFold = canFold;
        this.canCheck = canCheck;
        this.canCall = canCall;
        this.callAmount = callAmount;
        this.callToTotal = callToTotal;
        this.canBet = canBet;
        this.minBet = minBet;
        this.maxBet = maxBet;
        this.canRaise = canRaise;
        this.minRaise = minRaise;
        this.maxRaise = maxRaise;
        this.canAllIn = canAllIn;
        this.allInToTotal = allInToTotal;
        this.isFullRaiseAllowed = isFullRaiseAllowed;
    }

    public static LegalActions none() {
        return new LegalActions(false, false, false, 0, 0, false, 0, 0, false, 0, 0, false, 0, false);
    }

    // Standard JavaBean getters for Jackson/Android D8 compatibility
    public boolean isCanFold() { return canFold; }
    public boolean isCanCheck() { return canCheck; }
    public boolean isCanCall() { return canCall; }
    public long getCallAmount() { return callAmount; }
    public long getCallToTotal() { return callToTotal; }
    public boolean isCanBet() { return canBet; }
    public long getMinBet() { return minBet; }
    public long getMaxBet() { return maxBet; }
    public boolean isCanRaise() { return canRaise; }
    public long getMinRaise() { return minRaise; }
    public long getMaxRaise() { return maxRaise; }
    public boolean isCanAllIn() { return canAllIn; }
    public long getAllInToTotal() { return allInToTotal; }
    public boolean getIsFullRaiseAllowed() { return isFullRaiseAllowed; }

    // Legacy record-style accessors preserved for existing callers
    public boolean canFold() { return canFold; }
    public boolean canCheck() { return canCheck; }
    public boolean canCall() { return canCall; }
    public long callAmount() { return callAmount; }
    public long callToTotal() { return callToTotal; }
    public boolean canBet() { return canBet; }
    public long minBet() { return minBet; }
    public long maxBet() { return maxBet; }
    public boolean canRaise() { return canRaise; }
    public long minRaise() { return minRaise; }
    public long maxRaise() { return maxRaise; }
    public boolean canAllIn() { return canAllIn; }
    public long allInToTotal() { return allInToTotal; }
    public boolean isFullRaiseAllowed() { return isFullRaiseAllowed; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LegalActions that)) return false;
        return canFold == that.canFold
                && canCheck == that.canCheck
                && canCall == that.canCall
                && callAmount == that.callAmount
                && callToTotal == that.callToTotal
                && canBet == that.canBet
                && minBet == that.minBet
                && maxBet == that.maxBet
                && canRaise == that.canRaise
                && minRaise == that.minRaise
                && maxRaise == that.maxRaise
                && canAllIn == that.canAllIn
                && allInToTotal == that.allInToTotal
                && isFullRaiseAllowed == that.isFullRaiseAllowed;
    }

    @Override
    public int hashCode() {
        return Objects.hash(canFold, canCheck, canCall, callAmount, callToTotal, canBet, minBet, maxBet,
                canRaise, minRaise, maxRaise, canAllIn, allInToTotal, isFullRaiseAllowed);
    }

    @Override
    public String toString() {
        return "LegalActions{canFold=" + canFold + ", canCheck=" + canCheck + ", canCall=" + canCall
                + ", callAmount=" + callAmount + ", callToTotal=" + callToTotal + ", canBet=" + canBet
                + ", minBet=" + minBet + ", maxBet=" + maxBet + ", canRaise=" + canRaise
                + ", minRaise=" + minRaise + ", maxRaise=" + maxRaise + ", canAllIn=" + canAllIn
                + ", allInToTotal=" + allInToTotal + ", isFullRaiseAllowed=" + isFullRaiseAllowed + '}';
    }
}
