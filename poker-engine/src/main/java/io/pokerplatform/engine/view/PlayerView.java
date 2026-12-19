package io.pokerplatform.engine.view;

import io.pokerplatform.engine.card.Card;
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
        pots = List.copyOf(pots);
        communityCards = List.copyOf(communityCards);
        myHoleCards = List.copyOf(myHoleCards);
        seats = List.copyOf(seats);
        showdownHands = List.copyOf(showdownHands);
        winnerIds = List.copyOf(winnerIds);
    }

    public boolean isMyTurn() {
        return viewerPlayerId != null && viewerPlayerId.equals(activePlayerId);
    }
}
