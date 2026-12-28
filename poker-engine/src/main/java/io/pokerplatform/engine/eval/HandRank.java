package io.pokerplatform.engine.eval;

import io.pokerplatform.engine.card.Card;
import java.util.ArrayList;
import java.util.Collections;
import io.pokerplatform.engine.card.Rank;

import java.util.List;
import java.util.Objects;

/**
 * Comparable evaluation result for a poker hand.
 * Higher {@link #score()} always represents a strictly stronger hand.
 * Equal scores indicate an exact tie (split pot).
 */
public record HandRank(
        HandCategory category,
        int score,
        List<Rank> primaryRanks,
        List<Card> bestFive,
        String description
) implements Comparable<HandRank> {

    public HandRank {
        Objects.requireNonNull(category, "category must not be null");
        primaryRanks = Collections.unmodifiableList(new ArrayList<>(primaryRanks));
        bestFive = Collections.unmodifiableList(new ArrayList<>(bestFive));
        Objects.requireNonNull(description, "description must not be null");
    }

    @Override
    public int compareTo(HandRank other) {
        return Integer.compare(this.score, other.score);
    }

    public boolean beats(HandRank other) {
        return this.score > other.score;
    }

    public boolean ties(HandRank other) {
        return this.score == other.score;
    }
}
