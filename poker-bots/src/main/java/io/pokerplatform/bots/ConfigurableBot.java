package io.pokerplatform.bots;

import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.Random;

/**
 * Configurable heuristic bot operating strictly on the public {@link PlayerView}.
 * Behavior is parameterized by tightness, aggression, and bluff frequency.
 */
public final class ConfigurableBot implements PokerBot {
    private final String id;
    private final String name;
    private final HeuristicConfig config;
    private final Random random;

    public ConfigurableBot(
            String id,
            String name,
            double tightness,
            double aggression,
            double bluffFrequency,
            long seed
    ) {
        this.id = id;
        this.name = name;
        this.config = HeuristicConfig.forCustom(
                clamp01(tightness),
                clamp01(aggression),
                clamp01(bluffFrequency)
        );
        this.random = new Random(seed);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String style() {
        return BotType.CUSTOM.name();
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        return HeuristicEngine.decide(id, config, view, random);
    }

    private static double clamp01(double v) {
        return Math.max(0.05, Math.min(0.95, v));
    }
}