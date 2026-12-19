package io.pokerplatform.bots;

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
 * Heuristic rule-based bot evaluating preflop starting strength, postflop made hands,
 * simple flush/straight draws, and pot odds. Supports configurable aggression profiles.
 */
public final class RuleBasedBot implements PokerBot {
    public enum Profile {
        /** Tight-Aggressive: selective preflop, aggressive with strong hands. */
        TAG(0.56, 0.72, 0.68, 0.10),
        /** Loose-Aggressive: plays wider ranges, higher bluff frequency. */
        LAG(0.36, 0.56, 0.50, 0.24),
        /** Balanced: well-rounded default heuristic profile. */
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
    private final Random random;

    public RuleBasedBot(String id, String name, Profile profile, long seed) {
        this.id = id;
        this.name = name;
        this.profile = profile;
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
        LegalActions legal = view.legalActions();
        if (view.myHoleCards().size() < 2) {
            return safePassive(legal);
        }

        double roll = random.nextDouble();
        double bb = Math.max(1, view.config().bigBlind());
        double callPressure = legal.canCall() ? (double) legal.callAmount() / Math.max(1, view.totalPot() + legal.callAmount()) : 0.0;

        if (view.phase() == GamePhase.PRE_FLOP) {
            return decidePreflop(view, legal, roll, callPressure, bb);
        }
        return decidePostflop(view, legal, roll, callPressure);
    }

    private PlayerAction decidePreflop(PlayerView view, LegalActions legal, double roll, double callPressure, double bb) {
        double strength = evaluatePreflopStrength(view.myHoleCards().get(0), view.myHoleCards().get(1));
        boolean facingRaise = view.currentBet() > bb;
        double adjustedCall = profile.preflopCallThreshold + (facingRaise ? callPressure * 0.25 : 0.0);

        if (strength >= profile.preflopRaiseThreshold + 0.14) {
            if (legal.canRaise()) {
                long target = clamp(Math.round(view.currentBet() * 2.8), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(id, target);
            }
            if (legal.canAllIn() && strength >= 0.90) {
                return PlayerAction.allIn(id);
            }
        }

        if (strength >= profile.preflopRaiseThreshold) {
            if (legal.canRaise() && roll < 0.72) {
                long target = clamp(Math.round(Math.max(view.currentBet() * 2.3, bb * 3.0)), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(id, target);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        if (legal.canCheck()) {
            if (roll < profile.bluffFrequency * 0.6 && legal.canRaise()) {
                long target = clamp(Math.round(bb * 2.5), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(id, target);
            }
            return PlayerAction.check(id);
        }

        if (strength >= adjustedCall) {
            return PlayerAction.call(id);
        }

        // Occasional defended bluff/steal vs small raises
        if (!facingRaise && roll < profile.bluffFrequency * 0.4 && legal.canCall()) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decidePostflop(PlayerView view, LegalActions legal, double roll, double callPressure) {
        List<Card> combined = new ArrayList<>(2 + view.communityCards().size());
        combined.addAll(view.myHoleCards());
        combined.addAll(view.communityCards());

        HandRank rank = HandEvaluator.evaluate(combined);
        double madeStrength = mapHandStrength(rank);
        boolean hasDraw = (view.communityCards().size() < 5) && (hasFlushDraw(combined) || hasStraightDraw(combined));
        double totalStrength = Math.min(1.0, madeStrength + (hasDraw ? 0.14 : 0.0));

        // Monster hands: build the pot aggressively
        if (madeStrength >= 0.84) {
            if (legal.canBet()) {
                long target = clamp(Math.round(Math.max(view.totalPot() * 0.75, legal.minBet())), legal.minBet(), legal.maxBet());
                return PlayerAction.bet(id, target);
            }
            if (legal.canRaise()) {
                long target = clamp(Math.round(view.currentBet() + view.totalPot() * 0.85), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(id, target);
            }
            return legal.canAllIn() ? PlayerAction.allIn(id) : safePassive(legal);
        }

        // Strong made hands or strong draws
        if (totalStrength >= profile.postflopAggressionThreshold) {
            if (legal.canBet() && roll < 0.72) {
                long target = clamp(Math.round(Math.max(view.totalPot() * 0.55, legal.minBet())), legal.minBet(), legal.maxBet());
                return PlayerAction.bet(id, target);
            }
            if (legal.canRaise() && madeStrength >= 0.70 && roll < 0.55) {
                long target = clamp(Math.round(view.currentBet() + view.totalPot() * 0.6), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(id, target);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        // Free check option with occasional stab bluff
        if (legal.canCheck()) {
            if (legal.canBet() && (hasDraw || roll < profile.bluffFrequency)) {
                long target = clamp(Math.round(Math.max(view.totalPot() * 0.45, legal.minBet())), legal.minBet(), legal.maxBet());
                return PlayerAction.bet(id, target);
            }
            return PlayerAction.check(id);
        }

        // Facing a bet: compare rough equity against pot odds
        double estimatedEquity = Math.min(0.95, totalStrength * 0.85);
        if (estimatedEquity + 0.05 >= callPressure) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction safePassive(LegalActions legal) {
        if (legal.canCheck()) {
            return PlayerAction.check(id);
        }
        if (legal.canCall()) {
            return PlayerAction.call(id);
        }
        if (legal.canFold()) {
            return PlayerAction.fold(id);
        }
        return PlayerAction.allIn(id);
    }

    /** Normalized Chen-style preflop score in [0.0, 1.0]. */
    static double evaluatePreflopStrength(Card a, Card b) {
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
            if (suited) {
                score += 2.0;
            }
            score -= switch (gap) {
                case 1 -> 0.0;
                case 2 -> 1.0;
                case 3 -> 2.0;
                case 4 -> 4.0;
                default -> 5.0;
            };
            if (gap <= 2 && hi < 12) {
                score += 1.0;
            }
        }
        return Math.max(0.0, Math.min(1.0, score / 14.0));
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
                int pairVal = rank.primaryRanks().get(0).value();
                yield 0.36 + (pairVal / 14.0) * 0.24;
            }
            case HIGH_CARD -> {
                int highVal = rank.primaryRanks().get(0).value();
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
            if (counts[s.ordinal()] == 4) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasStraightDraw(List<Card> cards) {
        int mask = 0;
        for (Card c : cards) {
            mask |= 1 << (c.rank().value() - 2);
        }
        // Check any 5-card window with exactly 4 present bits (open-ended or gutshot)
        for (int low = 0; low <= 8; low++) {
            int window = (mask >> low) & 0b11111;
            if (Integer.bitCount(window) == 4) {
                return true;
            }
        }
        // Wheel window A-2-3-4-5
        int wheelMask = ((mask >> 12) & 1) | ((mask & 0b1111) << 1);
        return Integer.bitCount(wheelMask) == 4;
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}
