package io.pokerplatform.engine.eval;

import io.pokerplatform.engine.card.Card;
import java.util.Collections;
import java.util.Arrays;
import io.pokerplatform.engine.card.Rank;
import io.pokerplatform.engine.card.Suit;

import java.util.ArrayList;
import java.util.List;

/**
 * Fast, exact, thread-safe No-Limit Texas Hold'em hand evaluator for 5 to 7 cards.
 * Uses rank bitmasks and suit/rank frequency buckets with zero combination-generation overhead.
 */
public final class HandEvaluator {
    private static final int WHEEL_MASK = (1 << 12) | (1 << 3) | (1 << 2) | (1 << 1) | 1; // A-5-4-3-2

    private HandEvaluator() {
    }

    public static HandRank evaluate(List<Card> cards) {
        if (cards == null || cards.size() < 5 || cards.size() > 7) {
            throw new IllegalArgumentException("Hand evaluation requires 5 to 7 cards, got: " + (cards == null ? 0 : cards.size()));
        }
        Card[] arr = new Card[cards.size()];
        for (int i = 0; i < cards.size(); i++) {
            arr[i] = cards.get(i);
        }
        return evaluate(arr, arr.length);
    }

    public static HandRank evaluate(Card[] cards, int count) {
        if (count < 5 || count > 7) {
            throw new IllegalArgumentException("Hand evaluation requires 5 to 7 cards, got: " + count);
        }

        int[] rankCounts = new int[15]; // indexed by Rank.value() 2..14
        int[] suitCounts = new int[4];
        int[] suitMasks = new int[4];
        int allRanksMask = 0;

        long seenCardsMask = 0L;
        for (int i = 0; i < count; i++) {
            Card c = cards[i];
            if (c == null) {
                throw new IllegalArgumentException("Card must not be null");
            }
            long cardBit = 1L << c.id();
            if ((seenCardsMask & cardBit) != 0L) {
                throw new IllegalArgumentException("Duplicate card detected: " + c.code());
            }
            seenCardsMask |= cardBit;
            int rv = c.rank().value();
            int bit = 1 << (rv - 2);
            int s = c.suit().ordinal();
            rankCounts[rv]++;
            suitCounts[s]++;
            suitMasks[s] |= bit;
            allRanksMask |= bit;
        }

        int flushSuitIdx = -1;
        for (int s = 0; s < 4; s++) {
            if (suitCounts[s] >= 5) {
                flushSuitIdx = s;
                break;
            }
        }

        // 1. Straight Flush / Royal Flush
        if (flushSuitIdx >= 0) {
            int sfHigh = findStraightHigh(suitMasks[flushSuitIdx]);
            if (sfHigh > 0) {
                HandCategory cat = (sfHigh == 14) ? HandCategory.ROYAL_FLUSH : HandCategory.STRAIGHT_FLUSH;
                int score = packScore(cat, sfHigh, 0, 0, 0, 0);
                Suit flushSuit = Suit.values()[flushSuitIdx];
                List<Card> best = pickStraightCards(cards, count, sfHigh, flushSuit);
                String desc = (cat == HandCategory.ROYAL_FLUSH)
                        ? "Royal Flush"
                        : "Straight Flush, " + Rank.fromValue(sfHigh).singularName() + " high";
                return new HandRank(cat, score, Collections.unmodifiableList(Arrays.asList(Rank.fromValue(sfHigh))), best, desc);
            }
        }

        // Collect rank multiplicity buckets (descending from Ace to Two)
        int quadRank = 0;
        int trip1 = 0;
        int trip2 = 0;
        int pair1 = 0;
        int pair2 = 0;
        for (int r = 14; r >= 2; r--) {
            int cnt = rankCounts[r];
            if (cnt == 4) {
                quadRank = r;
            } else if (cnt == 3) {
                if (trip1 == 0) {
                    trip1 = r;
                } else {
                    trip2 = r;
                }
            } else if (cnt == 2) {
                if (pair1 == 0) {
                    pair1 = r;
                } else if (pair2 == 0) {
                    pair2 = r;
                }
            }
        }

        // 2. Four of a Kind
        if (quadRank > 0) {
            int kicker = highestSingleExcluding(rankCounts, quadRank, 0);
            int score = packScore(HandCategory.FOUR_OF_A_KIND, quadRank, kicker, 0, 0, 0);
            List<Card> best = new ArrayList<>(5);
            addCardsOfRank(cards, count, quadRank, 4, best);
            addCardsOfRank(cards, count, kicker, 1, best);
            Rank qr = Rank.fromValue(quadRank);
            Rank kr = Rank.fromValue(kicker);
            return new HandRank(
                    HandCategory.FOUR_OF_A_KIND,
                    score,
                    Collections.unmodifiableList(Arrays.asList(qr, kr)),
                    best,
                    "Four of a Kind, " + qr.pluralName() + " (" + kr.singularName() + " kicker)"
            );
        }

        // 3. Full House (trips + pair, or two trips in 7 cards)
        if (trip1 > 0 && (trip2 > 0 || pair1 > 0)) {
            int fullPair = Math.max(trip2, pair1);
            int score = packScore(HandCategory.FULL_HOUSE, trip1, fullPair, 0, 0, 0);
            List<Card> best = new ArrayList<>(5);
            addCardsOfRank(cards, count, trip1, 3, best);
            addCardsOfRank(cards, count, fullPair, 2, best);
            Rank tr = Rank.fromValue(trip1);
            Rank pr = Rank.fromValue(fullPair);
            return new HandRank(
                    HandCategory.FULL_HOUSE,
                    score,
                    Collections.unmodifiableList(Arrays.asList(tr, pr)),
                    best,
                    "Full House, " + tr.pluralName() + " full of " + pr.pluralName()
            );
        }

        // 4. Flush
        if (flushSuitIdx >= 0) {
            Suit flushSuit = Suit.values()[flushSuitIdx];
            int mask = suitMasks[flushSuitIdx];
            int[] top5 = new int[5];
            int found = 0;
            for (int r = 14; r >= 2 && found < 5; r--) {
                if ((mask & (1 << (r - 2))) != 0) {
                    top5[found++] = r;
                }
            }
            int score = packScore(HandCategory.FLUSH, top5[0], top5[1], top5[2], top5[3], top5[4]);
            List<Card> best = new ArrayList<>(5);
            List<Rank> ranks = new ArrayList<>(5);
            for (int r : top5) {
                ranks.add(Rank.fromValue(r));
                addCardOfRankAndSuit(cards, count, r, flushSuit, best);
            }
            return new HandRank(
                    HandCategory.FLUSH,
                    score,
                    ranks,
                    best,
                    "Flush, " + ranks.get(0).singularName() + " high"
            );
        }

        // 5. Straight
        int straightHigh = findStraightHigh(allRanksMask);
        if (straightHigh > 0) {
            int score = packScore(HandCategory.STRAIGHT, straightHigh, 0, 0, 0, 0);
            List<Card> best = pickStraightCards(cards, count, straightHigh, null);
            Rank hr = Rank.fromValue(straightHigh);
            return new HandRank(
                    HandCategory.STRAIGHT,
                    score,
                    Collections.unmodifiableList(Arrays.asList(hr)),
                    best,
                    "Straight, " + hr.singularName() + " high"
            );
        }

        // 6. Three of a Kind
        if (trip1 > 0) {
            int k1 = highestSingleExcluding(rankCounts, trip1, 0);
            int k2 = highestSingleExcluding(rankCounts, trip1, k1);
            int score = packScore(HandCategory.THREE_OF_A_KIND, trip1, k1, k2, 0, 0);
            List<Card> best = new ArrayList<>(5);
            addCardsOfRank(cards, count, trip1, 3, best);
            addCardsOfRank(cards, count, k1, 1, best);
            addCardsOfRank(cards, count, k2, 1, best);
            Rank tr = Rank.fromValue(trip1);
            return new HandRank(
                    HandCategory.THREE_OF_A_KIND,
                    score,
                    Collections.unmodifiableList(Arrays.asList(tr, Rank.fromValue(k1), Rank.fromValue(k2))),
                    best,
                    "Three of a Kind, " + tr.pluralName()
            );
        }

        // 7. Two Pair
        if (pair1 > 0 && pair2 > 0) {
            int kicker = highestSingleExcluding(rankCounts, pair1, pair2);
            int score = packScore(HandCategory.TWO_PAIR, pair1, pair2, kicker, 0, 0);
            List<Card> best = new ArrayList<>(5);
            addCardsOfRank(cards, count, pair1, 2, best);
            addCardsOfRank(cards, count, pair2, 2, best);
            addCardsOfRank(cards, count, kicker, 1, best);
            Rank p1 = Rank.fromValue(pair1);
            Rank p2 = Rank.fromValue(pair2);
            return new HandRank(
                    HandCategory.TWO_PAIR,
                    score,
                    Collections.unmodifiableList(Arrays.asList(p1, p2, Rank.fromValue(kicker))),
                    best,
                    "Two Pair, " + p1.pluralName() + " and " + p2.pluralName()
            );
        }

        // 8. One Pair
        if (pair1 > 0) {
            int k1 = highestSingleExcluding(rankCounts, pair1, 0);
            int k2 = highestSingleExcludingTwo(rankCounts, pair1, k1, 0);
            int k3 = highestSingleExcludingTwo(rankCounts, pair1, k1, k2);
            int score = packScore(HandCategory.ONE_PAIR, pair1, k1, k2, k3, 0);
            List<Card> best = new ArrayList<>(5);
            addCardsOfRank(cards, count, pair1, 2, best);
            addCardsOfRank(cards, count, k1, 1, best);
            addCardsOfRank(cards, count, k2, 1, best);
            addCardsOfRank(cards, count, k3, 1, best);
            Rank p = Rank.fromValue(pair1);
            return new HandRank(
                    HandCategory.ONE_PAIR,
                    score,
                    Collections.unmodifiableList(Arrays.asList(p, Rank.fromValue(k1), Rank.fromValue(k2), Rank.fromValue(k3))),
                    best,
                    "Pair of " + p.pluralName()
            );
        }

        // 9. High Card
        int[] top5 = new int[5];
        int found = 0;
        for (int r = 14; r >= 2 && found < 5; r--) {
            if (rankCounts[r] > 0) {
                top5[found++] = r;
            }
        }
        int score = packScore(HandCategory.HIGH_CARD, top5[0], top5[1], top5[2], top5[3], top5[4]);
        List<Card> best = new ArrayList<>(5);
        List<Rank> ranks = new ArrayList<>(5);
        for (int r : top5) {
            ranks.add(Rank.fromValue(r));
            addCardsOfRank(cards, count, r, 1, best);
        }
        return new HandRank(
                HandCategory.HIGH_CARD,
                score,
                ranks,
                best,
                ranks.get(0).singularName() + " High"
        );
    }

    /**
     * Lightweight summary of a player's current made hand using 2 to 7 available cards.
     * For 5 to 7 cards this delegates directly to {@link #evaluate(List)}.
     */
    public record CurrentHand(
            HandCategory category,
            String displayName,
            String description,
            List<Card> bestCards
    ) {
        public CurrentHand {
            bestCards = Collections.unmodifiableList(new ArrayList<>(bestCards));
        }
    }

    /**
     * Evaluates a player's current made hand from their hole cards and currently dealt community cards.
     * Returns {@code null} when fewer than 2 cards are available.
     */
    public static CurrentHand evaluateCurrentHand(List<Card> holeCards, List<Card> communityCards) {
        int holeCount = holeCards == null ? 0 : holeCards.size();
        int boardCount = communityCards == null ? 0 : communityCards.size();
        int total = holeCount + boardCount;
        if (holeCount == 0 || total < 2) {
            return null;
        }

        List<Card> combined = new ArrayList<>(total);
        combined.addAll(holeCards);
        if (boardCount > 0) {
            combined.addAll(communityCards);
        }
        if (combined.size() >= 5 && combined.size() <= 7) {
            HandRank rank = evaluate(combined);
            return new CurrentHand(rank.category(), rank.category().displayName(), rank.description(), rank.bestFive());
        }
        if (combined.size() > 7) {
            throw new IllegalArgumentException("Hand evaluation supports at most 7 cards, got: " + combined.size());
        }

        // Pre-flop (2 cards) or partial board (3-4 cards): evaluate rank multiplicities using the same rules
        int[] rankCounts = new int[15];
        long seenCardsMask = 0L;
        Card[] arr = combined.toArray(new Card[0]);
        for (Card c : arr) {
            if (c == null) {
                throw new IllegalArgumentException("Card must not be null");
            }
            long cardBit = 1L << c.id();
            if ((seenCardsMask & cardBit) != 0L) {
                throw new IllegalArgumentException("Duplicate card detected: " + c.code());
            }
            seenCardsMask |= cardBit;
            rankCounts[c.rank().value()]++;
        }

        int quadRank = 0;
        int tripRank = 0;
        int pair1 = 0;
        int pair2 = 0;
        for (int r = 14; r >= 2; r--) {
            int cnt = rankCounts[r];
            if (cnt == 4) {
                quadRank = r;
            } else if (cnt == 3) {
                tripRank = r;
            } else if (cnt == 2) {
                if (pair1 == 0) {
                    pair1 = r;
                } else {
                    pair2 = r;
                }
            }
        }

        List<Card> best = new ArrayList<>(combined.size());
        if (quadRank > 0) {
            Rank qr = Rank.fromValue(quadRank);
            addCardsOfRank(arr, arr.length, quadRank, 4, best);
            return new CurrentHand(HandCategory.FOUR_OF_A_KIND, HandCategory.FOUR_OF_A_KIND.displayName(),
                    "Four of a Kind, " + qr.pluralName(), best);
        }
        if (tripRank > 0) {
            Rank tr = Rank.fromValue(tripRank);
            addCardsOfRank(arr, arr.length, tripRank, 3, best);
            return new CurrentHand(HandCategory.THREE_OF_A_KIND, HandCategory.THREE_OF_A_KIND.displayName(),
                    "Three of a Kind, " + tr.pluralName(), best);
        }
        if (pair1 > 0 && pair2 > 0) {
            Rank p1 = Rank.fromValue(pair1);
            Rank p2 = Rank.fromValue(pair2);
            addCardsOfRank(arr, arr.length, pair1, 2, best);
            addCardsOfRank(arr, arr.length, pair2, 2, best);
            return new CurrentHand(HandCategory.TWO_PAIR, HandCategory.TWO_PAIR.displayName(),
                    "Two Pair, " + p1.pluralName() + " and " + p2.pluralName(), best);
        }
        if (pair1 > 0) {
            Rank p = Rank.fromValue(pair1);
            addCardsOfRank(arr, arr.length, pair1, 2, best);
            return new CurrentHand(HandCategory.ONE_PAIR, HandCategory.ONE_PAIR.displayName(),
                    "Pair of " + p.pluralName(), best);
        }
        int highRank = highestSingleExcluding(rankCounts, 0, 0);
        Rank hr = Rank.fromValue(highRank);
        addCardsOfRank(arr, arr.length, highRank, 1, best);
        return new CurrentHand(HandCategory.HIGH_CARD, HandCategory.HIGH_CARD.displayName(),
                hr.singularName() + " High", best);
    }

    /**
     * Returns a lightweight integer score for fast comparisons in simulations without constructing card lists.
     */
    public static int evaluateScore(Card[] cards, int count) {
        return evaluate(cards, count).score();
    }

    private static int findStraightHigh(int mask) {
        for (int high = 14; high >= 6; high--) {
            int window = 0b11111 << (high - 6);
            if ((mask & window) == window) {
                return high;
            }
        }
        if ((mask & WHEEL_MASK) == WHEEL_MASK) {
            return 5;
        }
        return 0;
    }

    private static int packScore(HandCategory category, int r1, int r2, int r3, int r4, int r5) {
        return (category.ordinal() << 20)
                | (r1 << 16)
                | (r2 << 12)
                | (r3 << 8)
                | (r4 << 4)
                | r5;
    }

    private static int highestSingleExcluding(int[] rankCounts, int exclude1, int exclude2) {
        for (int r = 14; r >= 2; r--) {
            if (r != exclude1 && r != exclude2 && rankCounts[r] > 0) {
                return r;
            }
        }
        return 0;
    }

    private static int highestSingleExcludingTwo(int[] rankCounts, int exclude1, int exclude2, int exclude3) {
        for (int r = 14; r >= 2; r--) {
            if (r != exclude1 && r != exclude2 && r != exclude3 && rankCounts[r] > 0) {
                return r;
            }
        }
        return 0;
    }

    private static void addCardsOfRank(Card[] cards, int count, int rankValue, int limit, List<Card> out) {
        int added = 0;
        for (int i = 0; i < count && added < limit; i++) {
            if (cards[i].rank().value() == rankValue) {
                out.add(cards[i]);
                added++;
            }
        }
    }

    private static void addCardOfRankAndSuit(Card[] cards, int count, int rankValue, Suit suit, List<Card> out) {
        for (int i = 0; i < count; i++) {
            if (cards[i].rank().value() == rankValue && cards[i].suit() == suit) {
                out.add(cards[i]);
                return;
            }
        }
    }

    private static List<Card> pickStraightCards(Card[] cards, int count, int straightHigh, Suit requiredSuit) {
        List<Card> best = new ArrayList<>(5);
        int[] needed = (straightHigh == 5)
                ? new int[]{5, 4, 3, 2, 14}
                : new int[]{straightHigh, straightHigh - 1, straightHigh - 2, straightHigh - 3, straightHigh - 4};
        for (int rv : needed) {
            if (requiredSuit != null) {
                addCardOfRankAndSuit(cards, count, rv, requiredSuit, best);
            } else {
                addCardsOfRank(cards, count, rv, 1, best);
            }
        }
        return best;
    }
}
