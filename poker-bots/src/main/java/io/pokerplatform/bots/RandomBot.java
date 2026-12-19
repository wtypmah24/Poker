package io.pokerplatform.bots;

import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Baseline bot that selects uniformly among legal actions with sensible bounded bet sizing.
 * Deterministic when supplied with a fixed random seed.
 */
public final class RandomBot implements PokerBot {
    private final String id;
    private final String name;
    private final Random random;

    public RandomBot(String id, String name, long seed) {
        this.id = id;
        this.name = name;
        this.random = new Random(seed);
    }

    public RandomBot(String id, String name) {
        this(id, name, System.nanoTime());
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
        return "RANDOM";
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        LegalActions legal = view.legalActions();
        List<PlayerAction> options = new ArrayList<>();

        if (legal.canFold()) {
            options.add(PlayerAction.fold(id));
        }
        if (legal.canCheck()) {
            options.add(PlayerAction.check(id));
        }
        if (legal.canCall()) {
            options.add(PlayerAction.call(id));
        }
        if (legal.canBet()) {
            long sizing = pickRandomSizing(legal.minBet(), legal.maxBet(), view.totalPot());
            options.add(PlayerAction.bet(id, sizing));
        }
        if (legal.canRaise()) {
            long sizing = pickRandomSizing(legal.minRaise(), legal.maxRaise(), view.totalPot());
            options.add(PlayerAction.raise(id, sizing));
        }
        if (legal.canAllIn() && random.nextInt(10) == 0) {
            options.add(PlayerAction.allIn(id));
        }

        if (options.isEmpty()) {
            if (legal.canCheck()) {
                return PlayerAction.check(id);
            }
            if (legal.canCall()) {
                return PlayerAction.call(id);
            }
            if (legal.canAllIn()) {
                return PlayerAction.allIn(id);
            }
            return PlayerAction.fold(id);
        }

        return options.get(random.nextInt(options.size()));
    }

    private long pickRandomSizing(long min, long max, long pot) {
        if (max <= min) {
            return min;
        }
        long potCap = Math.max(min, Math.min(max, pot + min));
        long span = potCap - min;
        return span <= 0 ? min : min + (Math.abs(random.nextLong()) % (span + 1));
    }
}
