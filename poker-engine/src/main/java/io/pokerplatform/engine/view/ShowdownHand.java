package io.pokerplatform.engine.view;

import io.pokerplatform.engine.card.Card;
import java.util.ArrayList;
import java.util.Collections;
import io.pokerplatform.engine.eval.HandCategory;

import java.util.List;

/**
 * Public showdown reveal details for a player whose cards were shown.
 */
public record ShowdownHand(
        String playerId,
        List<Card> holeCards,
        HandCategory category,
        String description,
        List<Card> bestFive,
        long totalWon
) {
    public ShowdownHand {
        holeCards = Collections.unmodifiableList(new ArrayList<>(holeCards));
        bestFive = Collections.unmodifiableList(new ArrayList<>(bestFive));
    }
}
