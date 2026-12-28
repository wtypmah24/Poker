package io.pokerplatform.engine.tournament;

import java.util.Objects;

/**
 * Single blind/ante level in a Sit & Go or Multi-Table Tournament structure.
 * Implemented as a standard POJO (with legacy record-style accessors) for Android D8/Jackson compatibility.
 */
public final class BlindLevel {
    private final int level;
    private final long smallBlind;
    private final long bigBlind;
    private final long ante;
    private final int durationSeconds;

    public BlindLevel(int level, long smallBlind, long bigBlind, long ante, int durationSeconds) {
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
        this.level = level;
        this.smallBlind = smallBlind;
        this.bigBlind = bigBlind;
        this.ante = ante;
        this.durationSeconds = durationSeconds;
    }

    public int getLevel() { return level; }
    public long getSmallBlind() { return smallBlind; }
    public long getBigBlind() { return bigBlind; }
    public long getAnte() { return ante; }
    public int getDurationSeconds() { return durationSeconds; }

    public int level() { return level; }
    public long smallBlind() { return smallBlind; }
    public long bigBlind() { return bigBlind; }
    public long ante() { return ante; }
    public int durationSeconds() { return durationSeconds; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BlindLevel that)) return false;
        return level == that.level
                && smallBlind == that.smallBlind
                && bigBlind == that.bigBlind
                && ante == that.ante
                && durationSeconds == that.durationSeconds;
    }

    @Override
    public int hashCode() {
        return Objects.hash(level, smallBlind, bigBlind, ante, durationSeconds);
    }

    @Override
    public String toString() {
        return "BlindLevel{level=" + level + ", sb=" + smallBlind + ", bb=" + bigBlind
                + ", ante=" + ante + ", durationSeconds=" + durationSeconds + '}';
    }
}
