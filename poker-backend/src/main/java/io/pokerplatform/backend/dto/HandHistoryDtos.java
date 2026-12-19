package io.pokerplatform.backend.dto;

import java.util.List;

public final class HandHistoryDtos {
    private HandHistoryDtos() {
    }

    public record HandSummary(
            String tableId,
            long handNumber,
            long seed,
            long totalPot,
            List<String> communityCards,
            List<String> winnerNames,
            String winningHand,
            boolean reachedShowdown,
            int actionCount
    ) {
    }

    public record ReplayStep(
            int stepIndex,
            String phase,
            String label,
            List<String> board,
            String actorName,
            String action,
            long amount
    ) {
    }

    public record HandReplayDto(
            String tableId,
            long handNumber,
            long seed,
            long smallBlind,
            long bigBlind,
            long totalPot,
            List<String> communityCards,
            List<ReplayStep> steps,
            List<String> finalWinners
    ) {
    }

    public record StoredHand(HandSummary summary, HandReplayDto replay) {
    }
}
