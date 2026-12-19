package io.pokerplatform.engine.game;

/**
 * Finite state machine phases of a No-Limit Texas Hold'em hand.
 */
public enum GamePhase {
    WAITING,
    PRE_FLOP,
    FLOP,
    TURN,
    RIVER,
    SHOWDOWN,
    HAND_COMPLETE;

    public boolean isHandInProgress() {
        return this != WAITING && this != HAND_COMPLETE;
    }

    public boolean isBettingPhase() {
        return this == PRE_FLOP || this == FLOP || this == TURN || this == RIVER;
    }
}
