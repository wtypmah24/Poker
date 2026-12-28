package io.pokerplatform.engine.view;

import io.pokerplatform.engine.card.Card;
import java.util.ArrayList;
import java.util.Collections;
import io.pokerplatform.engine.game.PlayerStatus;

import java.util.List;

/**
 * Public (plus conditionally self/showdown-visible) snapshot of a single seat.
 */
public record SeatView(
        int seatIndex,
        String playerId,
        String displayName,
        boolean isBot,
        long stack,
        PlayerStatus status,
        boolean sitOutNextHand,
        long streetContribution,
        long totalContribution,
        boolean isDealer,
        boolean isSmallBlind,
        boolean isBigBlind,
        boolean isCurrentTurn,
        boolean hasHoleCards,
        /** Populated only for the viewing player or after showdown reveal; empty otherwise. */
        List<Card> holeCards,
        String lastAction,
        long lastActionAmount
) {
    public SeatView {
        holeCards = holeCards == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(holeCards));
    }
}
