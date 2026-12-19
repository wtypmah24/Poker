package io.pokerplatform.engine.game;

import io.pokerplatform.engine.card.Card;

import java.util.ArrayList;
import java.util.List;

/**
 * Mutable internal state for a single seat at a table.
 * Never exposed directly outside the engine.
 */
final class SeatState {
    final int seatIndex;
    final String playerId;
    String displayName;
    final boolean isBot;
    long stack;
    PlayerStatus status;
    boolean sitOutNextHand;
    final List<Card> holeCards = new ArrayList<>(2);
    long streetContribution;
    long totalContribution;
    String lastAction;
    long lastActionAmount;

    SeatState(int seatIndex, String playerId, String displayName, boolean isBot, long stack) {
        this.seatIndex = seatIndex;
        this.playerId = playerId;
        this.displayName = displayName;
        this.isBot = isBot;
        this.stack = stack;
        this.status = PlayerStatus.ACTIVE;
    }

    void resetForNewHand() {
        holeCards.clear();
        streetContribution = 0;
        totalContribution = 0;
        lastAction = null;
        lastActionAmount = 0;
        if (sitOutNextHand) {
            status = PlayerStatus.SITTING_OUT;
        } else if (stack > 0 && status != PlayerStatus.SITTING_OUT && status != PlayerStatus.ELIMINATED) {
            status = PlayerStatus.ACTIVE;
        } else if (stack <= 0) {
            status = PlayerStatus.ELIMINATED;
        }
    }

    long commit(long requestedAmount) {
        long actual = Math.min(requestedAmount, stack);
        stack -= actual;
        streetContribution += actual;
        totalContribution += actual;
        if (stack == 0 && status == PlayerStatus.ACTIVE) {
            status = PlayerStatus.ALL_IN;
        }
        return actual;
    }
}
