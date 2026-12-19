package io.pokerplatform.bots;

import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

/**
 * Stable, framework-independent AI bot contract.
 * <p>
 * Implementations receive strictly a {@link PlayerView}, which contains only public table state,
 * the bot's own hole cards, and authoritative legal actions. Opponents' unrevealed cards and
 * internal engine state are never accessible.
 */
public interface PokerBot {
    /** Unique identifier matching the bot's seated {@code playerId}. */
    String id();

    /** Human-readable display name. */
    String name();

    /** Short strategy/style tag (e.g., {@code "RANDOM"}, {@code "TAG"}, {@code "LAG"}, {@code "BALANCED"}). */
    String style();

    /** Chooses a legal action given the bot's current private view of the table. */
    PlayerAction decide(PlayerView view);
}
