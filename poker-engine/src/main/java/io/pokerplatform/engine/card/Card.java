package io.pokerplatform.engine.card;

import java.util.Objects;

/**
 * Immutable playing card backed by a flyweight cache of all 52 standard cards.
 */
public final class Card implements Comparable<Card> {
    public static final int DECK_SIZE = 52;

    private static final Card[] CACHE = new Card[DECK_SIZE];

    static {
        for (Suit suit : Suit.values()) {
            for (Rank rank : Rank.values()) {
                int id = suit.ordinal() * 13 + rank.bitIndex();
                CACHE[id] = new Card(id, rank, suit);
            }
        }
    }

    private final int id;
    private final Rank rank;
    private final Suit suit;
    private final String code;

    private Card(int id, Rank rank, Suit suit) {
        this.id = id;
        this.rank = rank;
        this.suit = suit;
        this.code = "" + rank.code() + suit.code();
    }

    public static Card of(Rank rank, Suit suit) {
        Objects.requireNonNull(rank, "rank must not be null");
        Objects.requireNonNull(suit, "suit must not be null");
        return CACHE[suit.ordinal() * 13 + rank.bitIndex()];
    }

    public static Card fromId(int id) {
        if (id < 0 || id >= DECK_SIZE) {
            throw new IllegalArgumentException("Invalid card id: " + id);
        }
        return CACHE[id];
    }

    /** Parses a two-character card code such as {@code "As"}, {@code "Td"}, or {@code "7h"}. */
    public static Card fromCode(String code) {
        if (code == null || code.length() != 2) {
            throw new IllegalArgumentException("Invalid card code: " + code);
        }
        return of(Rank.fromCode(code.charAt(0)), Suit.fromCode(code.charAt(1)));
    }

    public int id() {
        return id;
    }

    public Rank rank() {
        return rank;
    }

    public Suit suit() {
        return suit;
    }

    /** Compact canonical code, e.g. {@code "As"}, {@code "Kh"}, {@code "2c"}. */
    public String code() {
        return code;
    }

    @Override
    public int compareTo(Card other) {
        int rankCmp = Integer.compare(this.rank.value(), other.rank.value());
        if (rankCmp != 0) {
            return rankCmp;
        }
        return Integer.compare(this.suit.ordinal(), other.suit.ordinal());
    }

    @Override
    public String toString() {
        return code;
    }
}
