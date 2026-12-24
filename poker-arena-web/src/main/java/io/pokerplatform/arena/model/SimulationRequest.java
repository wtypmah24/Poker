package io.pokerplatform.arena.model;

import java.util.List;

public record SimulationRequest(
        String mode,
        List<String> botIds,
        long smallBlind,
        long bigBlind,
        long startingStack,
        long buyIn,
        boolean autoRebuy,
        boolean useBotBankroll,
        int handCount,
        int tournamentCount,
        String blindSpeed,
        int handsPerLevel,
        long seed
) {
}