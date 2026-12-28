package io.pokerplatform.engine.view;

import io.pokerplatform.engine.card.Card;
import java.util.ArrayList;
import java.util.Collections;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.Pot;
import io.pokerplatform.engine.game.TableConfig;

import java.util.List;

/**
 * Hidden-information-safe immutable view of the table for a specific player (or spectator when {@code viewerPlayerId} is null).
 * Both human clients and AI bots consume this view — opponents' unrevealed cards are NEVER exposed here.
 */
public record PlayerView(
        String tableId,
        String viewerPlayerId,
        TableConfig config,
        long handNumber,
        GamePhase phase,
        int buttonSeat,
        int smallBlindSeat,
        int bigBlindSeat,
        int activeSeat,
        String activePlayerId,
        long currentBet,
        long minRaiseIncrement,
        long totalPot,
        List<Pot> pots,
        List<Card> communityCards,
        List<Card> myHoleCards,
        HandEvaluator.CurrentHand myCurrentHand,
        List<SeatView> seats,
        LegalActions legalActions,
        List<ShowdownHand> showdownHands,
        List<String> winnerIds
) {
    public PlayerView {
        pots = Collections.unmodifiableList(new ArrayList<>(pots));
        communityCards = Collections.unmodifiableList(new ArrayList<>(communityCards));
        myHoleCards = Collections.unmodifiableList(new ArrayList<>(myHoleCards));
        seats = Collections.unmodifiableList(new ArrayList<>(seats));
        showdownHands = Collections.unmodifiableList(new ArrayList<>(showdownHands));
        winnerIds = Collections.unmodifiableList(new ArrayList<>(winnerIds));
    }

    public boolean isMyTurn() {
        return viewerPlayerId != null && viewerPlayerId.equals(activePlayerId);
    }
}
