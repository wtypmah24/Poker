package io.pokerplatform.engine.tournament;

import java.util.Objects;

/**
 * Virtual prize distribution entry for a finishing placement.
 * Implemented as a standard POJO (with legacy record-style accessors) for Android D8/Jackson compatibility.
 */
public final class Payout {
    private final int place;
    private final double percentage;
    private final long chips;

    public Payout(int place, double percentage, long chips) {
        this.place = place;
        this.percentage = percentage;
        this.chips = chips;
    }

    public int getPlace() { return place; }
    public double getPercentage() { return percentage; }
    public long getChips() { return chips; }

    public int place() { return place; }
    public double percentage() { return percentage; }
    public long chips() { return chips; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Payout that)) return false;
        return place == that.place
                && Double.compare(that.percentage, percentage) == 0
                && chips == that.chips;
    }

    @Override
    public int hashCode() {
        return Objects.hash(place, percentage, chips);
    }

    @Override
    public String toString() {
        return "Payout{place=" + place + ", percentage=" + percentage + ", chips=" + chips + '}';
    }
}
