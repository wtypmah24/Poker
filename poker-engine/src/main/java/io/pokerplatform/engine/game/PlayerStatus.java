package io.pokerplatform.engine.game;

/**
 * Lifecycle state of a seated player at a poker table.
 */
public enum PlayerStatus {
    ACTIVE,
    FOLDED,
    ALL_IN,
    SITTING_OUT,
    ELIMINATED;

    public boolean isInHand() {
        return this == ACTIVE || this == ALL_IN;
    }
}
