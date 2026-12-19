package io.pokerplatform.engine.game;

import java.util.Objects;

/**
 * Immutable player action submitted to the poker engine.
 * <p>
 * For {@link ActionType#BET} and {@link ActionType#RAISE}, {@code amount} represents
 * the player's desired <b>total contribution for the current betting street</b> ("bet/raise to X").
 * For {@link ActionType#FOLD}, {@link ActionType#CHECK}, {@link ActionType#CALL}, and
 * {@link ActionType#ALL_IN}, {@code amount} is ignored by the engine and computed authoritatively.
 */
public record PlayerAction(String playerId, ActionType type, long amount) {
    public PlayerAction {
        Objects.requireNonNull(playerId, "playerId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        if (amount < 0) {
            throw new IllegalArgumentException("Action amount must not be negative: " + amount);
        }
    }

    public static PlayerAction fold(String playerId) {
        return new PlayerAction(playerId, ActionType.FOLD, 0);
    }

    public static PlayerAction check(String playerId) {
        return new PlayerAction(playerId, ActionType.CHECK, 0);
    }

    public static PlayerAction call(String playerId) {
        return new PlayerAction(playerId, ActionType.CALL, 0);
    }

    public static PlayerAction bet(String playerId, long totalStreetAmount) {
        return new PlayerAction(playerId, ActionType.BET, totalStreetAmount);
    }

    public static PlayerAction raise(String playerId, long totalStreetAmount) {
        return new PlayerAction(playerId, ActionType.RAISE, totalStreetAmount);
    }

    public static PlayerAction allIn(String playerId) {
        return new PlayerAction(playerId, ActionType.ALL_IN, 0);
    }
}
