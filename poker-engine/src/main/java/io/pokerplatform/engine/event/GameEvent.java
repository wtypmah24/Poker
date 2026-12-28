package io.pokerplatform.engine.event;

import io.pokerplatform.engine.card.Card;
import java.util.ArrayList;
import java.util.Collections;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;

import java.util.List;

/**
 * Deterministic, structured events emitted by {@code TableEngine}.
 * Contains no wall-clock timestamps so identical seeds and actions always produce identical event streams.
 */
public sealed interface GameEvent permits
        GameEvent.PlayerSeated,
        GameEvent.PlayerLeft,
        GameEvent.PlayerRebought,
        GameEvent.BlindsChanged,
        GameEvent.HandStarted,
        GameEvent.BlindPosted,
        GameEvent.HoleCardsDealt,
        GameEvent.PlayerActed,
        GameEvent.StreetDealt,
        GameEvent.UncalledBetReturned,
        GameEvent.ShowdownRevealed,
        GameEvent.PotAwarded,
        GameEvent.PlayerEliminated,
        GameEvent.HandCompleted {

    long sequenceNumber();
    long handNumber();

    /** A player took a seat at the table. */
    record PlayerSeated(long sequenceNumber, long handNumber, int seatIndex, String playerId, String displayName, long stack, boolean isBot) implements GameEvent {}

    /** A player vacated a seat. */
    record PlayerLeft(long sequenceNumber, long handNumber, int seatIndex, String playerId, long returnedStack) implements GameEvent {}

    /** A player added virtual chips (rebuy/top-up). */
    record PlayerRebought(long sequenceNumber, long handNumber, String playerId, long amount, long newStack) implements GameEvent {}

    /** Table blind/ante configuration changed. */
    record BlindsChanged(long sequenceNumber, long handNumber, long smallBlind, long bigBlind, long ante) implements GameEvent {}

    /** New hand began with button, blinds, and deterministic seed. */
    record HandStarted(
            long sequenceNumber,
            long handNumber,
            long seed,
            int buttonSeat,
            int smallBlindSeat,
            int bigBlindSeat,
            long smallBlind,
            long bigBlind,
            long ante,
            List<String> participantIds
    ) implements GameEvent {
        public HandStarted {
            participantIds = Collections.unmodifiableList(new ArrayList<>(participantIds));
        }
    }

    /** Forced blind or ante posted. */
    record BlindPosted(long sequenceNumber, long handNumber, String playerId, String blindType, long amount, boolean allIn) implements GameEvent {}

    /** Hole cards dealt to a player (private event — filter before broadcasting!). */
    record HoleCardsDealt(long sequenceNumber, long handNumber, String playerId, List<Card> cards) implements GameEvent {
        public HoleCardsDealt {
            cards = Collections.unmodifiableList(new ArrayList<>(cards));
        }
    }

    /** Player completed a betting action. */
    record PlayerActed(
            long sequenceNumber,
            long handNumber,
            GamePhase phase,
            String playerId,
            ActionType action,
            long addedAmount,
            long totalStreetBet,
            long remainingStack,
            boolean isAllIn,
            boolean isFullRaise
    ) implements GameEvent {}

    /** Community cards dealt for Flop, Turn, or River. */
    record StreetDealt(long sequenceNumber, long handNumber, GamePhase phase, List<Card> newCards, List<Card> board) implements GameEvent {
        public StreetDealt {
            newCards = Collections.unmodifiableList(new ArrayList<>(newCards));
            board = Collections.unmodifiableList(new ArrayList<>(board));
        }
    }

    /** Uncalled portion of a bet/raise returned to the bettor. */
    record UncalledBetReturned(long sequenceNumber, long handNumber, String playerId, long amount) implements GameEvent {}

    /** Player's hole cards revealed at showdown with evaluated hand. */
    record ShowdownRevealed(
            long sequenceNumber,
            long handNumber,
            String playerId,
            List<Card> holeCards,
            HandCategory category,
            String description,
            List<Card> bestFive,
            int score
    ) implements GameEvent {
        public ShowdownRevealed {
            holeCards = Collections.unmodifiableList(new ArrayList<>(holeCards));
            bestFive = Collections.unmodifiableList(new ArrayList<>(bestFive));
        }
    }

    /** A main or side pot awarded to winner(s). */
    record PotAwarded(
            long sequenceNumber,
            long handNumber,
            int potIndex,
            long potAmount,
            String playerId,
            long awardedAmount,
            String winningHandDescription
    ) implements GameEvent {}

    /** A player finished a hand with zero chips and was eliminated. */
    record PlayerEliminated(long sequenceNumber, long handNumber, int seatIndex, String playerId) implements GameEvent {}

    /** Hand finished and chips settled. */
    record HandCompleted(long sequenceNumber, long handNumber, long totalPot, boolean reachedShowdown, List<String> winnerIds) implements GameEvent {
        public HandCompleted {
            winnerIds = Collections.unmodifiableList(new ArrayList<>(winnerIds));
        }
    }
}
