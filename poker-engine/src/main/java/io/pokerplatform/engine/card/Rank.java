package io.pokerplatform.engine.card;

/**
 * Standard playing card ranks from Two (2) to Ace (14).
 */
public enum Rank {
    TWO(2, '2', "Two", "Twos"),
    THREE(3, '3', "Three", "Threes"),
    FOUR(4, '4', "Four", "Fours"),
    FIVE(5, '5', "Five", "Fives"),
    SIX(6, '6', "Six", "Sixes"),
    SEVEN(7, '7', "Seven", "Sevens"),
    EIGHT(8, '8', "Eight", "Eights"),
    NINE(9, '9', "Nine", "Nines"),
    TEN(10, 'T', "Ten", "Tens"),
    JACK(11, 'J', "Jack", "Jacks"),
    QUEEN(12, 'Q', "Queen", "Queens"),
    KING(13, 'K', "King", "Kings"),
    ACE(14, 'A', "Ace", "Aces");

    private static final Rank[] BY_VALUE = new Rank[15];

    static {
        for (Rank rank : values()) {
            BY_VALUE[rank.value] = rank;
        }
    }

    private final int value;
    private final char code;
    private final String singularName;
    private final String pluralName;

    Rank(int value, char code, String singularName, String pluralName) {
        this.value = value;
        this.code = code;
        this.singularName = singularName;
        this.pluralName = pluralName;
    }

    public int value() {
        return value;
    }

    /** Zero-based index from 0 (TWO) to 12 (ACE), useful for bitmasks and arrays. */
    public int bitIndex() {
        return value - 2;
    }

    public char code() {
        return code;
    }

    public String singularName() {
        return singularName;
    }

    public String pluralName() {
        return pluralName;
    }

    public static Rank fromValue(int value) {
        if (value < 2 || value > 14) {
            throw new IllegalArgumentException("Invalid rank value: " + value);
        }
        return BY_VALUE[value];
    }

    public static Rank fromCode(char code) {
        return switch (Character.toUpperCase(code)) {
            case '2' -> TWO;
            case '3' -> THREE;
            case '4' -> FOUR;
            case '5' -> FIVE;
            case '6' -> SIX;
            case '7' -> SEVEN;
            case '8' -> EIGHT;
            case '9' -> NINE;
            case 'T' -> TEN;
            case 'J' -> JACK;
            case 'Q' -> QUEEN;
            case 'K' -> KING;
            case 'A' -> ACE;
            default -> throw new IllegalArgumentException("Invalid rank code: " + code);
        };
    }
}
