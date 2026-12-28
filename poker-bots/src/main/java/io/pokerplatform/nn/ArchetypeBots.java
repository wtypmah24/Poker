package io.pokerplatform.nn;

import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.bots.PokerMath;
import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * Distinct opponent archetypes used to train neural models to exploit diverse player styles.
 */
public final class ArchetypeBots {
    public enum Archetype {
        CALLING_STATION("Calling Station", "Loose passive archetype calling wide."),
        NIT("Nit", "Ultra-tight archetype playing only premiums."),
        MANIAC("Maniac", "Hyper-aggressive loose raising archetype."),
        LIMP_TRAPPER("Limp-Trapper", "Limps wide and slow-plays strong hands.");

        private final String label;
        private final String description;

        Archetype(String label, String description) {
            this.label = label;
            this.description = description;
        }

        public String label() {
            return label;
        }

        public String description() {
            return description;
        }

        public static Optional<Archetype> fromName(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return Optional.empty();
            }
            try {
                return Optional.of(Archetype.valueOf(raw.trim().toUpperCase()));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    private ArchetypeBots() {
    }

    public static PokerBot create(Archetype type, String id, String name, long seed) {
        return new ArchetypeImpl(id, name, type, seed);
    }

    public static PokerBot callingStation(String id, String name, long seed) {
        return create(Archetype.CALLING_STATION, id, name, seed);
    }

    public static PokerBot nit(String id, String name, long seed) {
        return create(Archetype.NIT, id, name, seed);
    }

    public static PokerBot maniac(String id, String name, long seed) {
        return create(Archetype.MANIAC, id, name, seed);
    }

    public static PokerBot limpTrapper(String id, String name, long seed) {
        return create(Archetype.LIMP_TRAPPER, id, name, seed);
    }

    private record ArchetypeImpl(
            String id,
            String name,
            Archetype type,
            Random rng
    ) implements PokerBot {
        ArchetypeImpl(String id, String name, Archetype type, long seed) {
            this(id, name, type, new Random(seed));
        }

        @Override
        public String style() {
            return type.name();
        }

        @Override
        public PlayerAction decide(PlayerView view) {
            LegalActions legal = view.legalActions();
            if (view.myHoleCards().size() < 2) {
                return passive(legal);
            }

            double roll = rng.nextDouble();
            double bb = Math.max(1.0, view.config().bigBlind());
            long pot = Math.max(view.config().bigBlind(), view.totalPot());

            if (view.phase() == GamePhase.PRE_FLOP) {
                double pre = PokerMath.evaluatePreflopStrength(view.myHoleCards().get(0), view.myHoleCards().get(1));
                return decidePreflop(view, legal, pre, roll, bb);
            }

            List<Card> combined = new ArrayList<>(view.myHoleCards());
            combined.addAll(view.communityCards());
            HandCategory cat = HandEvaluator.evaluate(combined).category();
            boolean onFlop = view.communityCards().size() == 3;
            return decidePostflop(view, legal, cat, onFlop, roll, pot);
        }

        private PlayerAction decidePreflop(
                PlayerView view, LegalActions legal, double pre, double roll, double bb
        ) {
            return switch (type) {
                case CALLING_STATION -> {
                    if (pre >= 0.85 && legal.canRaise() && roll < 0.35) {
                        yield PlayerAction.raise(id, PokerMath.clamp(Math.round(view.currentBet() * 2.5), legal.minRaise(), legal.maxRaise()));
                    }
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && (pre >= 0.28 || legal.callAmount() <= bb * 3)) yield PlayerAction.call(id);
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
                case NIT -> {
                    if (pre >= 0.72) {
                        if (legal.canRaise()) {
                            yield PlayerAction.raise(id, PokerMath.clamp(Math.round(Math.max(bb * 3, view.currentBet() * 2.8)), legal.minRaise(), legal.maxRaise()));
                        }
                        if (legal.canAllIn() && pre >= 0.88) yield PlayerAction.allIn(id);
                    }
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && pre >= 0.62 && legal.callAmount() <= bb * 4) yield PlayerAction.call(id);
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
                case MANIAC -> {
                    if (pre >= 0.36 && legal.canRaise() && roll < 0.65) {
                        yield PlayerAction.raise(id, PokerMath.clamp(Math.round(Math.max(bb * 3.2, view.currentBet() * 2.8)), legal.minRaise(), legal.maxRaise()));
                    }
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && pre >= 0.26) yield PlayerAction.call(id);
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
                case LIMP_TRAPPER -> {
                    // Rarely raises preflop; limps/calls wide (~65% of hands) to trap postflop
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && pre >= 0.24 && legal.callAmount() <= bb * 8) yield PlayerAction.call(id);
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
            };
        }

        private PlayerAction decidePostflop(
                PlayerView view, LegalActions legal, HandCategory cat, boolean onFlop, double roll, long pot
        ) {
            return switch (type) {
                case CALLING_STATION -> {
                    if (cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() && legal.canBet() && roll < 0.55) {
                        yield PlayerAction.bet(id, PokerMath.clamp(Math.round(pot * 0.6), legal.minBet(), legal.maxBet()));
                    }
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && (cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() || roll < 0.30)) {
                        yield PlayerAction.call(id);
                    }
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
                case NIT -> {
                    if (cat.ordinal() >= HandCategory.TWO_PAIR.ordinal()) {
                        if (legal.canBet()) {
                            yield PlayerAction.bet(id, PokerMath.clamp(Math.round(pot * 0.75), legal.minBet(), legal.maxBet()));
                        }
                        if (legal.canRaise()) {
                            yield PlayerAction.raise(id, PokerMath.clamp(Math.round(view.currentBet() + pot * 0.8), legal.minRaise(), legal.maxRaise()));
                        }
                    }
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && cat.ordinal() >= HandCategory.TWO_PAIR.ordinal())
                        yield PlayerAction.call(id);
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
                case MANIAC -> {
                    if (legal.canBet() && (cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() || roll < 0.58)) {
                        yield PlayerAction.bet(id, PokerMath.clamp(Math.round(pot * 0.90), legal.minBet(), legal.maxBet()));
                    }
                    if (legal.canRaise() && roll < 0.42) {
                        yield PlayerAction.raise(id, PokerMath.clamp(Math.round(view.currentBet() + pot * 0.90), legal.minRaise(), legal.maxRaise()));
                    }
                    if (legal.canCheck()) yield PlayerAction.check(id);
                    if (legal.canCall() && (cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() || roll < 0.35)) {
                        yield PlayerAction.call(id);
                    }
                    yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                }
                case LIMP_TRAPPER -> decideLimpTrapperPostflop(view, legal, cat, onFlop, roll, pot);
            };
        }

        private PlayerAction decideLimpTrapperPostflop(
                PlayerView view, LegalActions legal, HandCategory cat, boolean onFlop, double roll, long pot
        ) {
            boolean strongMade = cat.ordinal() >= HandCategory.TWO_PAIR.ordinal();
            if (onFlop) {
                if (legal.canCheck()) {
                    if (strongMade && roll < 0.25 && legal.canBet()) {
                        return PlayerAction.bet(id, PokerMath.clamp(Math.round(pot * 0.55), legal.minBet(), legal.maxBet()));
                    }
                    return PlayerAction.check(id);
                }
                if (legal.canCall() && (strongMade || (cat == HandCategory.ONE_PAIR && roll < 0.45))) {
                    return PlayerAction.call(id);
                }
                return legal.canFold() ? PlayerAction.fold(id) : passive(legal);
            }

            if (strongMade) {
                if (legal.canBet()) {
                    return PlayerAction.bet(id, PokerMath.clamp(Math.round(pot * 0.95), legal.minBet(), legal.maxBet()));
                }
                if (legal.canRaise()) {
                    return PlayerAction.raise(id, PokerMath.clamp(Math.round(view.currentBet() + pot * 0.95), legal.minRaise(), legal.maxRaise()));
                }
                return legal.canCall() ? PlayerAction.call(id) : passive(legal);
            }
            if (legal.canCheck()) return PlayerAction.check(id);
            if (legal.canCall() && cat == HandCategory.ONE_PAIR && roll < 0.35) return PlayerAction.call(id);
            return legal.canFold() ? PlayerAction.fold(id) : passive(legal);
        }

        private PlayerAction passive(LegalActions legal) {
            if (legal.canCheck()) return PlayerAction.check(id);
            if (legal.canCall()) return PlayerAction.call(id);
            if (legal.canFold()) return PlayerAction.fold(id);
            return PlayerAction.allIn(id);
        }
    }
}