package io.pokerplatform.bots;

import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.Random;

/**
 * Heuristic rule-based bot supporting preset aggression profiles (TAG, LAG, BALANCED).
 */
public final class RuleBasedBot implements PokerBot {
    public enum Profile {
        /**
         * Tight-Aggressive: selective preflop, aggressive with strong hands.
         */
        TAG(0.56, 0.72, 0.68, 0.10),
        /**
         * Loose-Aggressive: plays wider ranges, higher bluff frequency.
         */
        LAG(0.36, 0.56, 0.50, 0.24),
        /**
         * Balanced: well-rounded default heuristic profile.
         */
        BALANCED(0.46, 0.64, 0.60, 0.16);

        final double preflopCallThreshold;
        final double preflopRaiseThreshold;
        final double postflopAggressionThreshold;
        final double bluffFrequency;

        Profile(double preflopCallThreshold, double preflopRaiseThreshold, double postflopAggressionThreshold, double bluffFrequency) {
            this.preflopCallThreshold = preflopCallThreshold;
            this.preflopRaiseThreshold = preflopRaiseThreshold;
            this.postflopAggressionThreshold = postflopAggressionThreshold;
            this.bluffFrequency = bluffFrequency;
        }
    }

    private final String id;
    private final String name;
    private final Profile profile;
    private final HeuristicConfig config;
    private final Random random;

    public RuleBasedBot(String id, String name, Profile profile, long seed) {
        this.id = id;
        this.name = name;
        this.profile = profile;
        this.config = HeuristicConfig.forProfile(profile);
        this.random = new Random(seed);
    }

    public RuleBasedBot(String id, String name, Profile profile) {
        this(id, name, profile, System.nanoTime());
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
        return profile.name();
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        return HeuristicEngine.decide(id, config, view, random);
    }
}