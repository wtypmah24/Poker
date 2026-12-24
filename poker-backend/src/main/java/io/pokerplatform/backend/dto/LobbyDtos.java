package io.pokerplatform.backend.dto;

import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.Payout;

import java.util.List;

public final class LobbyDtos {
    private LobbyDtos() {
    }

    public record TableSummary(
            String tableId,
            String name,
            String mode,
            String tournamentId,
            long smallBlind,
            long bigBlind,
            long ante,
            long startingStack,
            int maxSeats,
            int occupiedSeats,
            int botCount,
            int spectators,
            String phase,
            long handNumber,
            long totalPot
    ) {
    }

    public record TournamentPlayerRow(
            String playerId,
            String displayName,
            boolean isBot,
            long chips,
            String status,
            int finishPlace,
            long prizeChips,
            String tableId
    ) {
    }

    public record TournamentSummary(
            String tournamentId,
            String name,
            String type,
            String status,
            int maxPlayers,
            int playersPerTable,
            int registeredCount,
            int remainingPlayers,
            long startingStack,
            long prizePool,
            String blindSpeed,
            int currentLevel,
            BlindLevel activeBlindLevel,
            long nextLevelSeconds,
            List<String> tableIds,
            List<Payout> payouts,
            List<TournamentPlayerRow> standings,
            List<String> registeredPlayerIds
    ) {
    }

    public record LobbySnapshot(
            List<TableSummary> cashTables,
            List<TournamentSummary> tournaments,
            List<BotRegistry.BotDescriptor> bots,
            int onlinePlayers
    ) {
    }

    public record ConnectedPayload(
            String playerId,
            String sessionToken,
            String displayName,
            String activeTableId,
            String activeTournamentId
    ) {
    }

    public record TableDeletedPayload(String tableId, String name) {
    }
}
