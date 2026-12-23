package io.pokerplatform.arena.bot;

import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.card.Suit;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Настраиваемый бот, использующий только публичный PlayerView.
 * Позволяет создавать пользовательских ботов с заданной тайтовостью, агрессией и частотой блефа.
 */
public final class ConfigurableBot implements PokerBot {
    private final String id;
    private final String name;
    private final double tightness;
    private final double aggression;
    private final double bluffFrequency;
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
        this.tightness = clamp01(tightness);
        this.aggression = clamp01(aggression);
        this.bluffFrequency = clamp01(bluffFrequency);
        this.random = new Random(seed);
    }

    public static PokerBot instantiate(
            String id,
            String name,
            String type,
            double tightness,
            double aggression,
            double bluffFrequency,
            long seed
    ) {
        if ("CUSTOM".equalsIgnoreCase(type)) {
            return new ConfigurableBot(id, name, tightness, aggression, bluffFrequency, seed);
        }
        return BotRegistry.create(type, id, name, seed);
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
        return "CUSTOM";
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        LegalActions legal = view.legalActions();
        if (view.myHoleCards().size() < 2) {
            return safePassive(legal);
        }

        double roll = random.nextDouble();
        double bb = Math.max(1.0, view.config().bigBlind());
        double callPressure = legal.canCall()
                ? (double) legal.callAmount() / Math.max(1.0, view.totalPot() + legal.callAmount())
                : 0.0;

        if (view.phase() == GamePhase.PRE_FLOP) {
            return decidePreflop(view, legal, roll, callPressure, bb);
        }
        return decidePostflop(view, legal, roll, callPressure);
    }

    private PlayerAction decidePreflop(
            PlayerView view,
            LegalActions legal,
            double roll,
            double callPressure,
            double bb
    ) {
        double strength = evaluatePreflopStrength(view.myHoleCards().get(0), view.myHoleCards().get(1));
        boolean facingRaise = view.currentBet() > bb;

        // Чем выше tightness, тем выше порог входа
        double callThreshold = 0.25 + tightness * 0.42 + (facingRaise ? callPressure * 0.25 : 0.0);
        double raiseThreshold = Math.min(0.92, callThreshold + (0.28 - aggression * 0.16));

        if (strength >= raiseThreshold + 0.12) {
            if (legal.canRaise()) {
                long target = clampLong(
                        Math.round(view.currentBet() * (2.3 + aggression)),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(id, target);
            }
            if (legal.canAllIn() && strength >= 0.88) {
                return PlayerAction.allIn(id);
            }
        }

        if (strength >= raiseThreshold) {
            if (legal.canRaise() && roll < (0.35 + aggression * 0.55)) {
                long target = clampLong(
                        Math.round(Math.max(view.currentBet() * 2.2, bb * 2.8)),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(id, target);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        if (legal.canCheck()) {
            if (roll < bluffFrequency * 0.7 && legal.canRaise()) {
                long target = clampLong(Math.round(bb * 2.5), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(id, target);
            }
            return PlayerAction.check(id);
        }

        if (strength >= callThreshold) {
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        if (!facingRaise && roll < bluffFrequency * 0.5 && legal.canCall()) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decidePostflop(
            PlayerView view,
            LegalActions legal,
            double roll,
            double callPressure
    ) {
        List<Card> combined = new ArrayList<>(2 + view.communityCards().size());
        combined.addAll(view.myHoleCards());
        combined.addAll(view.communityCards());

        HandRank rank = HandEvaluator.evaluate(combined);
        double madeStrength = mapHandStrength(rank);
        boolean hasDraw =
                view.communityCards().size() < 5 && (hasFlushDraw(combined) || hasStraightDraw(combined));
        double totalStrength = Math.min(1.0, madeStrength + (hasDraw ? 0.15 : 0.0));

        double betThreshold = 0.74 - aggression * 0.30;

        if (madeStrength >= 0.84) {
            if (legal.canBet()) {
                long target = clampLong(
                        Math.round(
                                Math.max(
                                        view.totalPot() * (0.55 + aggression * 0.4), legal.minBet()
                                )
                        ),
                        legal.minBet(),
                        legal.maxBet()
                );
                return PlayerAction.bet(id, target);
            }
            if (legal.canRaise()) {
                long target = clampLong(
                        Math.round(view.currentBet() + view.totalPot() * (0.6 + aggression * 0.45)),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(id, target);
            }
            return legal.canAllIn() ? PlayerAction.allIn(id) : safePassive(legal);
        }

        if (totalStrength >= betThreshold) {
            if (legal.canBet() && roll < (0.35 + aggression * 0.55)) {
                long target = clampLong(
                        Math.round(Math.max(view.totalPot() * 0.55, legal.minBet())),
                        legal.minBet(),
                        legal.maxBet()
                );
                return PlayerAction.bet(id, target);
            }
            if (legal.canRaise() && madeStrength >= 0.66 && roll < aggression * 0.7) {
                long target = clampLong(
                        Math.round(view.currentBet() + view.totalPot() * 0.6),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(id, target);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        if (legal.canCheck()) {
            if (legal.canBet() && (hasDraw || roll < bluffFrequency)) {
                long target = clampLong(
                        Math.round(Math.max(view.totalPot() * 0.45, legal.minBet())),
                        legal.minBet(),
                        legal.maxBet()
                );
                return PlayerAction.bet(id, target);
            }
            return PlayerAction.check(id);
        }

        double equity = Math.min(0.95, totalStrength * 0.86);
        if (equity + 0.05 >= callPressure) {
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction safePassive(LegalActions legal) {
        if (legal.canCheck()) return PlayerAction.check(id);
        if (legal.canCall()) return PlayerAction.call(id);
        if (legal.canFold()) return PlayerAction.fold(id);
        return PlayerAction.allIn(id);
    }

    private static double evaluatePreflopStrength(Card a, Card b) {
        int hi = Math.max(a.rank().value(), b.rank().value());
        int lo = Math.min(a.rank().value(), b.rank().value());
        boolean suited = a.suit() == b.suit();
        boolean paired = hi == lo;
        int gap = hi - lo;

        double score = switch (hi) {
            case 14 -> 10.0;
            case 13 -> 8.0;
            case 12 -> 7.0;
            case 11 -> 6.0;
            default -> hi / 2.0;
        };

        if (paired) {
            score = Math.max(5.0, score * 2.0);
        } else {
            if (suited) score += 2.0;
            score -= switch (gap) {
                case 1 -> 0.0;
                case 2 -> 1.0;
                case 3 -> 2.0;
                case 4 -> 4.0;
                default -> 5.0;
            };
            if (gap <= 2 && hi < 12) score += 1.0;
        }
        return Math.clamp(score / 14.0, 0.0, 1.0);
    }

    private static double mapHandStrength(HandRank rank) {
        HandCategory cat = rank.category();
        return switch (cat) {
            case ROYAL_FLUSH, STRAIGHT_FLUSH -> 0.99;
            case FOUR_OF_A_KIND -> 0.96;
            case FULL_HOUSE -> 0.92;
            case FLUSH -> 0.86;
            case STRAIGHT -> 0.80;
            case THREE_OF_A_KIND -> 0.72;
            case TWO_PAIR -> 0.64;
            case ONE_PAIR -> {
                int pairVal = rank.primaryRanks().isEmpty() ? 7 : rank.primaryRanks().getFirst().value();
                yield 0.36 + (pairVal / 14.0) * 0.24;
            }
            case HIGH_CARD -> {
                int highVal = rank.primaryRanks().isEmpty() ? 7 : rank.primaryRanks().getFirst().value();
                yield 0.08 + (highVal / 14.0) * 0.16;
            }
        };
    }

    private static boolean hasFlushDraw(List<Card> cards) {
        int[] counts = new int[4];
        for (Card c : cards) {
            counts[c.suit().ordinal()]++;
        }
        for (Suit s : Suit.values()) {
            if (counts[s.ordinal()] == 4) return true;
        }
        return false;
    }

    private static boolean hasStraightDraw(List<Card> cards) {
        int mask = 0;
        for (Card c : cards) {
            mask |= 1 << (c.rank().value() - 2);
        }
        for (int low = 0; low <= 8; low++) {
            int window = (mask >> low) & 0b11111;
            if (Integer.bitCount(window) == 4) return true;
        }
        int wheelMask = ((mask >> 12) & 1) | ((mask & 0b1111) << 1);
        return Integer.bitCount(wheelMask) == 4;
    }

    private static double clamp01(double v) {
        return Math.clamp(v, 0.05, 0.95);
    }

    private static long clampLong(long v, long min, long max) {
        return Math.max(min, Math.min(max, v));
    }
}