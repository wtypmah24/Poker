package io.pokerplatform.engine.card;

/**
 * Standard four playing card suits.
 */
public enum Suit {
    CLUBS('c', "♣"),
    DIAMONDS('d', "♦"),
    HEARTS('h', "♥"),
    SPADES('s', "♠");

    private final char code;
    private final String symbol;

    Suit(char code, String symbol) {
        this.code = code;
        this.symbol = symbol;
    }

    public char code() {
        return code;
    }

    public String symbol() {
        return symbol;
    }

    public static Suit fromCode(char code) {
        return switch (Character.toLowerCase(code)) {
            case 'c' -> CLUBS;
            case 'd' -> DIAMONDS;
            case 'h' -> HEARTS;
            case 's' -> SPADES;
            default -> throw new IllegalArgumentException("Invalid suit code: " + code);
        };
    }
}
