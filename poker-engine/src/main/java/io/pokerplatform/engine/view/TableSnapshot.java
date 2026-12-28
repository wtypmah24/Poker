package io.pokerplatform.engine.view;

import io.pokerplatform.engine.card.Card;
import java.util.ArrayList;
import java.util.Collections;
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
            holeCards = Collections.unmodifiableList(new ArrayList<>(holeCards));
        }
    }

    public TableSnapshot {
        pots = Collections.unmodifiableList(new ArrayList<>(pots));
        communityCards = Collections.unmodifiableList(new ArrayList<>(communityCards));
        seats = Collections.unmodifiableList(new ArrayList<>(seats));
        showdownHands = Collections.unmodifiableList(new ArrayList<>(showdownHands));
        winnerIds = Collections.unmodifiableList(new ArrayList<>(winnerIds));
    }
}
