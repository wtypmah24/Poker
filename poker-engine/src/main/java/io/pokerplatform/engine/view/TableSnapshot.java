package io.pokerplatform.engine.view;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.PlayerStatus;
import io.pokerplatform.engine.game.Pot;
import io.pokerplatform.engine.game.TableConfig;

import java.util.List;

/**
 * Complete authoritative snapshot of a table, including all hidden hole cards.
 * Intended strictly for engine inspection, persistence, debugging, and replay — NEVER send directly to players or bots.
 */
public record TableSnapshot(
        String tableId,
        TableConfig config,
        long handNumber,
        long lastHandSeed,
        GamePhase phase,
        int buttonSeat,
        int smallBlindSeat,
        int bigBlindSeat,
        int activeSeat,
        long currentBet,
        long lastFullRaiseSize,
        long totalPot,
        List<Pot> pots,
        List<Card> communityCards,
        List<FullSeatSnapshot> seats,
        List<ShowdownHand> showdownHands,
        List<String> winnerIds
) {
    public record FullSeatSnapshot(
            int seatIndex,
            String playerId,
            String displayName,
            boolean isBot,
            long stack,
            PlayerStatus status,
            boolean sitOutNextHand,
            long streetContribution,
            long totalContribution,
            List<Card> holeCards,
            String lastAction,
            long lastActionAmount
    ) {
        public FullSeatSnapshot {
            holeCards = List.copyOf(holeCards);
        }
    }

    public TableSnapshot {
        pots = List.copyOf(pots);
        communityCards = List.copyOf(communityCards);
        seats = List.copyOf(seats);
        showdownHands = List.copyOf(showdownHands);
        winnerIds = List.copyOf(winnerIds);
    }
}
