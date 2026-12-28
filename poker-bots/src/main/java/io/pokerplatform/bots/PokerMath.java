package io.pokerplatform.bots;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.card.Suit;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.game.PlayerStatus;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;

import java.util.List;
import java.util.Random;

/**
 * Shared poker math, board-texture helpers, and Monte Carlo equity estimators
 * used across heuristic bots and neural feature extraction.
 */
public final class PokerMath {
    private static final int RANGE_REJECTION_ATTEMPTS = 3;
    private static final double POSTFLOP_AIR_REJECT_TURN = 0.65;
    private static final double POSTFLOP_AIR_REJECT_RIVER_BET = 0.78;

    private PokerMath() {
    }

    /**
     * Normalized Chen-style preflop hand strength score in [0.0, 1.0].
     */
    public static double evaluatePreflopStrength(Card a, Card b) {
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
        return Math.max(0.0, Math.min(1.0, score / 14.0));
    }

    /**
     * Normalized postflop made-hand strength score in [0.0, 1.0].
     */
    public static double evaluateMadeHandStrength(HandRank rank) {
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
                int pairVal = rank.primaryRanks().isEmpty() ? 7 : rank.primaryRanks().get(0).value();
                yield 0.36 + (pairVal / 14.0) * 0.24;
            }
            case HIGH_CARD -> {
                int highVal = rank.primaryRanks().isEmpty() ? 7 : rank.primaryRanks().get(0).value();
                yield 0.08 + (highVal / 14.0) * 0.16;
            }
        };
    }

    /**
     * Uniform Monte Carlo equity estimate against {@code oppCount} random opponent hands.
     */
    public static double estimateEquity(
            List<Card> hole,
            List<Card> board,
            int oppCount,
            int trials,
            Random rng
    ) {
        return runMonteCarloEquity(
                hole,
                board,
                oppCount,
                trials,
                false,
                false,
                false,
                0.24,
                rng
        );
    }

    /**
     * Range-filtered Monte Carlo equity estimate using a neutral VPIP prior (24%).
     */
    public static double estimateRangeFilteredEquity(
            List<Card> hole,
            List<Card> board,
            int oppCount,
            int trials,
            boolean seriousPot,
            boolean facingBet,
            Random rng
    ) {
        return runMonteCarloEquity(
                hole,
                board,
                oppCount,
                trials,
                true,
                seriousPot,
                facingBet,
                0.24,
                rng
        );
    }

    /**
     * Range-filtered Monte Carlo equity estimate calibrated by observed opponent VPIP in [0, 1].
     */
    public static double estimateRangeFilteredEquity(
            List<Card> hole,
            List<Card> board,
            int oppCount,
            int trials,
            boolean seriousPot,
            boolean facingBet,
            double oppVpip,
            Random rng
    ) {
        return runMonteCarloEquity(hole, board, oppCount, trials, true, seriousPot, facingBet, oppVpip, rng);
    }

    private static double runMonteCarloEquity(
            List<Card> hole,
            List<Card> board,
            int oppCount,
            int trials,
            boolean filterRanges,
            boolean seriousPot,
            boolean facingBet,
            double oppVpip,
            Random rng
    ) {
        if (trials <= 0 || hole.size() < 2) {
            return 0.5;
        }

        long usedMask = 0L;
        for (Card c : hole) usedMask |= 1L << c.id();
        for (Card c : board) usedMask |= 1L << c.id();

        Card[] deck = new Card[Card.DECK_SIZE - hole.size() - board.size()];
        int deckLen = 0;
        for (int cardId = 0; cardId < Card.DECK_SIZE; cardId++) {
            if ((usedMask & (1L << cardId)) == 0L) {
                deck[deckLen++] = Card.fromId(cardId);
            }
        }

        int boardMissing = 5 - board.size();
        if (boardMissing + oppCount * 2 > deckLen) {
            return 0.5;
        }

        int currentCount = 2 + board.size();
        Card[] mySeven = new Card[7];
        Card[] oppSeven = new Card[7];
        Card[] oppCurrent = filterRanges ? new Card[currentCount] : null;

        mySeven[0] = hole.get(0);
        mySeven[1] = hole.get(1);
        for (int i = 0; i < board.size(); i++) {
            Card bc = board.get(i);
            mySeven[2 + i] = bc;
            oppSeven[2 + i] = bc;
            if (oppCurrent != null) {
                oppCurrent[2 + i] = bc;
            }
        }

        double clampedVpip = Math.max(0.08, Math.min(0.65, oppVpip));
        double preflopTrashCutoff = Math.max(0.14, Math.min(0.34, 0.38 - clampedVpip * 0.55));
        double preflopTrashRejectProb = Math.max(0.35, Math.min(0.78, 0.80 - clampedVpip * 0.65));

        boolean filterPostflopAir = filterRanges && board.size() >= 4 && seriousPot;
        double airRejectProb = (board.size() == 5 && facingBet)
                ? POSTFLOP_AIR_REJECT_RIVER_BET
                : POSTFLOP_AIR_REJECT_TURN;
        double scoreSum = 0.0;

        for (int t = 0; t < trials; t++) {
            for (int i = 0; i < boardMissing; i++) {
                swap(deck, i, i + rng.nextInt(deckLen - i));
            }
            for (int b = 0; b < boardMissing; b++) {
                Card drawn = deck[b];
                mySeven[2 + board.size() + b] = drawn;
                oppSeven[2 + board.size() + b] = drawn;
            }

            int myEval = HandEvaluator.evaluateScore(mySeven, 7);
            int bestOpp = Integer.MIN_VALUE;
            int tieCount = 0;

            int ptr = boardMissing;
            for (int o = 0; o < oppCount; o++) {
                if (filterRanges) {
                    sampleFilteredOpponentHand(
                            deck, ptr, deckLen, oppCurrent, currentCount,
                            seriousPot, preflopTrashCutoff, preflopTrashRejectProb,
                            filterPostflopAir, airRejectProb, rng
                    );
                } else {
                    swap(deck, ptr, ptr + rng.nextInt(deckLen - ptr));
                    swap(deck, ptr + 1, (ptr + 1) + rng.nextInt(deckLen - (ptr + 1)));
                }
                oppSeven[0] = deck[ptr++];
                oppSeven[1] = deck[ptr++];

                int oppEval = HandEvaluator.evaluateScore(oppSeven, 7);
                if (oppEval > bestOpp) {
                    bestOpp = oppEval;
                    tieCount = 1;
                } else if (oppEval == bestOpp) {
                    tieCount++;
                }
            }

            if (myEval > bestOpp) {
                scoreSum += 1.0;
            } else if (myEval == bestOpp) {
                scoreSum += 1.0 / (tieCount + 1);
            }
        }

        return scoreSum / trials;
    }

    private static void sampleFilteredOpponentHand(
            Card[] deck, int ptr, int deckLen, Card[] oppCurrent, int currentCount,
            boolean seriousPot, double trashCutoff, double trashRejectProb,
            boolean filterPostflopAir, double airRejectProb, Random rng
    ) {
        for (int attempt = 0; attempt < RANGE_REJECTION_ATTEMPTS; attempt++) {
            swap(deck, ptr, ptr + rng.nextInt(deckLen - ptr));
            swap(deck, ptr + 1, (ptr + 1) + rng.nextInt(deckLen - (ptr + 1)));

            if (isHandPlausibleForRange(
                    deck[ptr], deck[ptr + 1], oppCurrent, currentCount,
                    seriousPot, trashCutoff, trashRejectProb,
                    filterPostflopAir, airRejectProb, rng
            )) {
                return;
            }
        }
    }

    private static boolean isHandPlausibleForRange(
            Card cA, Card cB, Card[] oppCurrent, int currentCount,
            boolean seriousPot, double trashCutoff, double trashRejectProb,
            boolean filterPostflopAir, double airRejectProb, Random rng
    ) {
        if (seriousPot
                && evaluatePreflopStrength(cA, cB) < trashCutoff
                && rng.nextDouble() < trashRejectProb) {
            return false;
        }
        if (filterPostflopAir) {
            oppCurrent[0] = cA;
            oppCurrent[1] = cB;
            int oppCat = HandEvaluator.evaluateScore(oppCurrent, currentCount) >>> 20;
            return oppCat != 0 || !(rng.nextDouble() < airRejectProb);
        }
        return true;
    }

    private static void swap(Card[] deck, int i, int j) {
        Card tmp = deck[i];
        deck[i] = deck[j];
        deck[j] = tmp;
    }

    public static boolean hasFlushDraw(List<Card> cards) {
        int[] counts = new int[4];
        for (Card c : cards) {
            counts[c.suit().ordinal()]++;
        }
        for (Suit s : Suit.values()) {
            if (counts[s.ordinal()] == 4) return true;
        }
        return false;
    }

    public static boolean hasStraightDraw(List<Card> cards) {
        int mask = 0;
        for (Card c : cards) {
            mask |= 1 << (c.rank().value() - 2);
        }
        for (int low = 0; low <= 8; low++) {
            if (Integer.bitCount((mask >> low) & 0b11111) == 4) return true;
        }
        int wheelMask = ((mask >> 12) & 1) | ((mask & 0b1111) << 1);
        return Integer.bitCount(wheelMask) == 4;
    }

    public static boolean isBoardPaired(List<Card> board) {
        for (int i = 0; i < board.size(); i++) {
            for (int j = i + 1; j < board.size(); j++) {
                if (board.get(i).rank() == board.get(j).rank()) return true;
            }
        }
        return false;
    }

    public static boolean isBoardConnected(List<Card> board) {
        if (board.size() < 3) return false;
        int mask = 0;
        for (Card c : board) {
            mask |= 1 << (c.rank().value() - 2);
        }
        for (int low = 0; low <= 8; low++) {
            if (Integer.bitCount((mask >> low) & 0b11111) >= 3) return true;
        }
        return false;
    }

    public static int maxSuitCount(List<Card> board) {
        int[] counts = new int[4];
        int max = 0;
        for (Card c : board) {
            int cnt = ++counts[c.suit().ordinal()];
            if (cnt > max) max = cnt;
        }
        return max;
    }

    public static SeatView findSeat(PlayerView view, String playerId) {
        if (playerId == null) return null;
        for (SeatView seat : view.seats()) {
            if (playerId.equals(seat.playerId())) return seat;
        }
        return null;
    }

    public static int countPlayersInHand(PlayerView view) {
        int count = 0;
        for (SeatView s : view.seats()) {
            if (s.status() == PlayerStatus.ACTIVE || s.status() == PlayerStatus.ALL_IN) {
                count++;
            }
        }
        return count;
    }

    public static long clamp(long value, long min, long max) {
        if (min >= max) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}