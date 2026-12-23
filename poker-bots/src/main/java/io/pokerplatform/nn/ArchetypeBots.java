package io.pokerplatform.nn;

import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Набор покерных архетипов для обучения нейросети адаптации под разные типы соперников.
 */
public final class ArchetypeBots {
    private ArchetypeBots() {
    }

    public static PokerBot callingStation(String id, String name, long seed) {
        return new ArchetypeImpl(id, name, Type.CALLING_STATION, seed);
    }

    public static PokerBot nit(String id, String name, long seed) {
        return new ArchetypeImpl(id, name, Type.NIT, seed);
    }

    public static PokerBot maniac(String id, String name, long seed) {
        return new ArchetypeImpl(id, name, Type.MANIAC, seed);
    }

    public static PokerBot limpTrapper(String id, String name, long seed) {
        return new ArchetypeImpl(id, name, Type.LIMP_TRAPPER, seed);
    }

    private enum Type {CALLING_STATION, NIT, MANIAC, LIMP_TRAPPER}

    private record ArchetypeImpl(
            String id,
            String name,
            Type type,
            Random rng
    ) implements PokerBot {
            ArchetypeImpl(String id, String name, Type type, long seed) {
                this(id, name, type, new Random(seed));
            }

            @Override
            public String style() {
                return type.name();
            }

            @Override
            public PlayerAction decide(PlayerView view) {
                LegalActions legal = view.legalActions();
                if (view.myHoleCards().size() < 2) return passive(legal);

                double pre = preflopStrength(view.myHoleCards().get(0), view.myHoleCards().get(1));
                double roll = rng.nextDouble();
                double bb = Math.max(1.0, view.config().bigBlind());
                long pot = Math.max(view.config().bigBlind(), view.totalPot());

                if (view.phase() == GamePhase.PRE_FLOP) {
                    return switch (type) {
                        case CALLING_STATION -> {
                            if (pre >= 0.85 && legal.canRaise() && roll < 0.35) {
                                yield PlayerAction.raise(id, clamp(Math.round(view.currentBet() * 2.5), legal.minRaise(), legal.maxRaise()));
                            }
                            if (legal.canCheck()) yield PlayerAction.check(id);
                            if (legal.canCall() && (pre >= 0.28 || legal.callAmount() <= bb * 3))
                                yield PlayerAction.call(id);
                            yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                        }
                        case NIT -> {
                            if (pre >= 0.72) {
                                if (legal.canRaise())
                                    yield PlayerAction.raise(id, clamp(Math.round(Math.max(bb * 3, view.currentBet() * 2.8)), legal.minRaise(), legal.maxRaise()));
                                if (legal.canAllIn() && pre >= 0.88) yield PlayerAction.allIn(id);
                            }
                            if (legal.canCheck()) yield PlayerAction.check(id);
                            if (legal.canCall() && pre >= 0.62 && legal.callAmount() <= bb * 4) yield PlayerAction.call(id);
                            yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                        }
                        case MANIAC -> {
                            if (pre >= 0.36 && legal.canRaise() && roll < 0.65) {
                                yield PlayerAction.raise(id, clamp(Math.round(Math.max(bb * 3.2, view.currentBet() * 2.8)), legal.minRaise(), legal.maxRaise()));
                            }
                            if (legal.canCheck()) yield PlayerAction.check(id);
                            if (legal.canCall() && pre >= 0.26) yield PlayerAction.call(id);
                            yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                        }
                        case LIMP_TRAPPER -> {
                            // Как AlphaHoldem-v2: почти не рейзит префлоп, но заходит коллом с 65% рук
                            if (legal.canCheck()) yield PlayerAction.check(id);
                            if (legal.canCall() && pre >= 0.24 && legal.callAmount() <= bb * 8) yield PlayerAction.call(id);
                            yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                        }
                    };
                }

                List<Card> combined = new ArrayList<>(view.myHoleCards());
                combined.addAll(view.communityCards());
                HandCategory cat = HandEvaluator.evaluate(combined).category();
                boolean onFlop = view.communityCards().size() == 3;

                return switch (type) {
                    case CALLING_STATION -> {
                        if (cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() && legal.canBet() && roll < 0.55) {
                            yield PlayerAction.bet(id, clamp(Math.round(pot * 0.6), legal.minBet(), legal.maxBet()));
                        }
                        if (legal.canCheck()) yield PlayerAction.check(id);
                        if (legal.canCall() && (cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() || roll < 0.30)) {
                            yield PlayerAction.call(id);
                        }
                        yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                    }
                    case NIT -> {
                        if (cat.ordinal() >= HandCategory.TWO_PAIR.ordinal()) {
                            if (legal.canBet())
                                yield PlayerAction.bet(id, clamp(Math.round(pot * 0.75), legal.minBet(), legal.maxBet()));
                            if (legal.canRaise())
                                yield PlayerAction.raise(id, clamp(Math.round(view.currentBet() + pot * 0.8), legal.minRaise(), legal.maxRaise()));
                        }
                        if (legal.canCheck()) yield PlayerAction.check(id);
                        if (legal.canCall() && cat.ordinal() >= HandCategory.TWO_PAIR.ordinal())
                            yield PlayerAction.call(id);
                        yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                    }
                    case MANIAC -> {
                        if (legal.canBet() && (cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() || roll < 0.58)) {
                            yield PlayerAction.bet(id, clamp(Math.round(pot * 0.90), legal.minBet(), legal.maxBet()));
                        }
                        if (legal.canRaise() && roll < 0.42) {
                            yield PlayerAction.raise(id, clamp(Math.round(view.currentBet() + pot * 0.90), legal.minRaise(), legal.maxRaise()));
                        }
                        if (legal.canCheck()) yield PlayerAction.check(id);
                        if (legal.canCall() && (cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() || roll < 0.35)) {
                            yield PlayerAction.call(id);
                        }
                        yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                    }
                    case LIMP_TRAPPER -> {
                        // На флопе фолдит воздух (~70%), с сильной рукой чек-коллит, а на тёрне/ривере бьёт крупно
                        boolean strongMade = cat.ordinal() >= HandCategory.TWO_PAIR.ordinal();
                        if (onFlop) {
                            if (legal.canCheck()) {
                                if (strongMade && roll < 0.25 && legal.canBet()) {
                                    yield PlayerAction.bet(id, clamp(Math.round(pot * 0.55), legal.minBet(), legal.maxBet()));
                                }
                                yield PlayerAction.check(id);
                            }
                            if (legal.canCall() && (strongMade || (cat == HandCategory.ONE_PAIR && roll < 0.45))) {
                                yield PlayerAction.call(id);
                            }
                            yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                        } else {
                            if (strongMade) {
                                if (legal.canBet())
                                    yield PlayerAction.bet(id, clamp(Math.round(pot * 0.95), legal.minBet(), legal.maxBet()));
                                if (legal.canRaise())
                                    yield PlayerAction.raise(id, clamp(Math.round(view.currentBet() + pot * 0.95), legal.minRaise(), legal.maxRaise()));
                                yield legal.canCall() ? PlayerAction.call(id) : passive(legal);
                            }
                            if (legal.canCheck()) yield PlayerAction.check(id);
                            if (legal.canCall() && cat == HandCategory.ONE_PAIR && roll < 0.35) yield PlayerAction.call(id);
                            yield legal.canFold() ? PlayerAction.fold(id) : passive(legal);
                        }
                    }
                };
            }

            private PlayerAction passive(LegalActions legal) {
                if (legal.canCheck()) return PlayerAction.check(id);
                if (legal.canCall()) return PlayerAction.call(id);
                if (legal.canFold()) return PlayerAction.fold(id);
                return PlayerAction.allIn(id);
            }

            private static double preflopStrength(Card a, Card b) {
                int hi = Math.max(a.rank().value(), b.rank().value());
                int lo = Math.min(a.rank().value(), b.rank().value());
                boolean suited = a.suit() == b.suit();
                boolean paired = hi == lo;
                int gap = hi - lo;
                double s = switch (hi) {
                    case 14 -> 10.0;
                    case 13 -> 8.0;
                    case 12 -> 7.0;
                    case 11 -> 6.0;
                    default -> hi / 2.0;
                };
                if (paired) s = Math.max(5.0, s * 2.0);
                else {
                    if (suited) s += 2.0;
                    s -= switch (gap) {
                        case 1 -> 0.0;
                        case 2 -> 1.0;
                        case 3 -> 2.0;
                        case 4 -> 4.0;
                        default -> 5.0;
                    };
                    if (gap <= 2 && hi < 12) s += 1.0;
                }
                return Math.clamp(s / 14.0, 0.0, 1.0);
            }

            private static long clamp(long v, long min, long max) {
                return Math.max(min, Math.min(max, v));
            }
        }
}