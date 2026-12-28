package io.pokerplatform.engine.game;

/**
 * Immutable configuration for a No-Limit Texas Hold'em table.
 */
public record TableConfig(
        String tableId,
        int maxSeats,
        long smallBlind,
        long bigBlind,
        long ante,
        long startingStack,
        boolean allowRebuy
) {
    public TableConfig {
        if (tableId == null || tableId.trim().isEmpty()) {
            throw new IllegalArgumentException("tableId must not be blank");
        }
        if (maxSeats < 2 || maxSeats > 10) {
            throw new IllegalArgumentException("maxSeats must be between 2 and 10, got: " + maxSeats);
        }
        if (smallBlind <= 0) {
            throw new IllegalArgumentException("smallBlind must be positive");
        }
        if (bigBlind < smallBlind) {
            throw new IllegalArgumentException("bigBlind must be >= smallBlind");
        }
        if (ante < 0) {
            throw new IllegalArgumentException("ante must not be negative");
        }
        if (startingStack <= 0) {
            throw new IllegalArgumentException("startingStack must be positive");
        }
    }

    public TableConfig withBlinds(long newSmallBlind, long newBigBlind, long newAnte) {
        return new TableConfig(tableId, maxSeats, newSmallBlind, newBigBlind, newAnte, startingStack, allowRebuy);
    }

    public static TableConfig cashGame(String tableId, int maxSeats, long smallBlind, long bigBlind, long startingStack) {
        return new TableConfig(tableId, maxSeats, smallBlind, bigBlind, 0, startingStack, true);
    }

    public static TableConfig tournament(String tableId, int maxSeats, long smallBlind, long bigBlind, long ante, long startingStack) {
        return new TableConfig(tableId, maxSeats, smallBlind, bigBlind, ante, startingStack, false);
    }
}
