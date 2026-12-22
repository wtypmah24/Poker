package io.pokerplatform.backend.dto;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.stats.HudStats;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;
import io.pokerplatform.engine.view.ShowdownHand;

import java.util.List;
import java.util.Set;

/**
 * Clean JSON representation of a hidden-information-safe {@link PlayerView}.
 */
public record TableViewDto(
        String tableId,
        String name,
        String mode,
        String tournamentId,
        String viewerPlayerId,
        boolean isSeated,
        int maxSeats,
        long smallBlind,
        long bigBlind,
        long ante,
        long startingStack,
        boolean allowRebuy,
        long handNumber,
        String phase,
        int buttonSeat,
        int smallBlindSeat,
        int bigBlindSeat,
        int activeSeat,
        String activePlayerId,
        long currentBet,
        long minRaiseIncrement,
        long totalPot,
        List<PotDto> pots,
        List<String> communityCards,
        List<String> myHoleCards,
        CurrentHandDto myCurrentHand,
        List<SeatDto> seats,
        LegalActions legalActions,
        List<ShowdownDto> showdownHands,
        List<String> winnerIds,
        List<ActionLogEntry> recentLogs,
        int spectatorCount,
        int tournamentLevel,
        long tournamentNextLevelSeconds,
        String tournamentStatus,
        List<HudStats> playerStats
) {
    public record CurrentHandDto(
            String category,
            String displayName,
            String description,
            List<String> bestCards
    ) {
    }

    public record PotDto(long amount, List<String> eligiblePlayerIds) {
    }

    public record SeatDto(
            int seatIndex,
            String playerId,
            String displayName,
            boolean isBot,
            boolean isOnline,
            long stack,
            String status,
            boolean sitOutNextHand,
            long streetContribution,
            long totalContribution,
            boolean isDealer,
            boolean isSmallBlind,
            boolean isBigBlind,
            boolean isCurrentTurn,
            boolean hasHoleCards,
            List<String> holeCards,
            String lastAction,
            long lastActionAmount
    ) {
    }

    public record ShowdownDto(
            String playerId,
            List<String> holeCards,
            String category,
            String description,
            List<String> bestFive,
            long totalWon
    ) {
    }

    public record ActionLogEntry(long id, long handNumber, String kind, String message) {
    }

    public static TableViewDto from(
            PlayerView view,
            String name,
            String mode,
            String tournamentId,
            Set<String> onlinePlayerIds,
            List<ActionLogEntry> recentLogs,
            int spectatorCount,
            int tournamentLevel,
            long tournamentNextLevelSeconds,
            String tournamentStatus,
            List<HudStats> playerStats
    ) {
        boolean isSeated = view.viewerPlayerId() != null && view.seats().stream()
                .anyMatch(s -> s.playerId().equals(view.viewerPlayerId()));

        List<PotDto> pots = view.pots().stream()
                .map(p -> new PotDto(p.amount(), p.eligiblePlayerIds()))
                .toList();

        List<String> board = view.communityCards().stream().map(Card::code).toList();
        List<String> myCards = view.myHoleCards().stream().map(Card::code).toList();
        CurrentHandDto myCurrentHand = toCurrentHandDto(view.myCurrentHand());

        List<SeatDto> seats = view.seats().stream()
                .map(s -> toSeatDto(s, onlinePlayerIds))
                .toList();

        List<ShowdownDto> showdown = view.showdownHands().stream()
                .map(TableViewDto::toShowdownDto)
                .toList();

        return new TableViewDto(
                view.tableId(),
                name,
                mode,
                tournamentId,
                view.viewerPlayerId(),
                isSeated,
                view.config().maxSeats(),
                view.config().smallBlind(),
                view.config().bigBlind(),
                view.config().ante(),
                view.config().startingStack(),
                view.config().allowRebuy(),
                view.handNumber(),
                view.phase().name(),
                view.buttonSeat(),
                view.smallBlindSeat(),
                view.bigBlindSeat(),
                view.activeSeat(),
                view.activePlayerId(),
                view.currentBet(),
                view.minRaiseIncrement(),
                view.totalPot(),
                pots,
                board,
                myCards,
                myCurrentHand,
                seats,
                view.legalActions(),
                showdown,
                view.winnerIds(),
                recentLogs,
                spectatorCount,
                tournamentLevel,
                tournamentNextLevelSeconds,
                tournamentStatus,
                playerStats != null ? List.copyOf(playerStats) : List.of()
        );
    }

    private static CurrentHandDto toCurrentHandDto(HandEvaluator.CurrentHand hand) {
        if (hand == null) {
            return null;
        }
        return new CurrentHandDto(
                hand.category().name(),
                hand.displayName(),
                hand.description(),
                hand.bestCards().stream().map(Card::code).toList()
        );
    }

    private static SeatDto toSeatDto(SeatView s, Set<String> onlinePlayerIds) {
        boolean online = s.isBot() || onlinePlayerIds.contains(s.playerId());
        return new SeatDto(
                s.seatIndex(),
                s.playerId(),
                s.displayName(),
                s.isBot(),
                online,
                s.stack(),
                s.status().name(),
                s.sitOutNextHand(),
                s.streetContribution(),
                s.totalContribution(),
                s.isDealer(),
                s.isSmallBlind(),
                s.isBigBlind(),
                s.isCurrentTurn(),
                s.hasHoleCards(),
                s.holeCards().stream().map(Card::code).toList(),
                s.lastAction(),
                s.lastActionAmount()
        );
    }

    private static ShowdownDto toShowdownDto(ShowdownHand sh) {
        return new ShowdownDto(
                sh.playerId(),
                sh.holeCards().stream().map(Card::code).toList(),
                sh.category().name(),
                sh.description(),
                sh.bestFive().stream().map(Card::code).toList(),
                sh.totalWon()
        );
    }
}
