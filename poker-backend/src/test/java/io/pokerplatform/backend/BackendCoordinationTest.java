package io.pokerplatform.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.pokerplatform.backend.service.PlayerSessionManager;
import io.pokerplatform.backend.service.PokerPlatformService;
import io.pokerplatform.backend.service.TableRoom;
import io.pokerplatform.backend.service.TournamentRoom;
import io.pokerplatform.backend.store.InMemoryGameTableRepository;
import io.pokerplatform.backend.store.InMemoryHandHistoryStore;
import io.pokerplatform.backend.store.InMemoryTournamentRepository;
import io.pokerplatform.engine.game.TableConfig;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.*;

class BackendCoordinationTest {

    @Test
    void multiTableTournamentCreatesMultipleTablesAndStartsCleanly() {
        ObjectMapper mapper = new ObjectMapper();
        PlayerSessionManager sessions = new PlayerSessionManager(mapper);
        InMemoryGameTableRepository tables = new InMemoryGameTableRepository();
        InMemoryHandHistoryStore history = new InMemoryHandHistoryStore();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        try {
            TournamentRoom mtt = new TournamentRoom(
                    "mtt-1", "Test MTT", "MTT", 12, 6, 1500, "TURBO",
                    sessions, tables, history, scheduler, t -> {}
            );
            mtt.fillWithBots(12, "MIXED");
            mtt.start();

            assertEquals(TournamentRoom.Status.RUNNING, mtt.status());
            assertEquals(2, mtt.tableIds().size(), "12 players at 6-max should create 2 tables");
            assertEquals(2, tables.findAll().size());
            assertEquals(12, mtt.toSummary().remainingPlayers());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void tableRoomEnforcesSeparateViewsAndRecordsHistory() {
        ObjectMapper mapper = new ObjectMapper();
        PlayerSessionManager sessions = new PlayerSessionManager(mapper);
        InMemoryHandHistoryStore history = new InMemoryHandHistoryStore();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        try {
            TableConfig cfg = TableConfig.cashGame("t-1", 6, 10, 20, 1000);
            TableRoom room = new TableRoom(
                    "Test Table", "CASH", null, cfg, false,
                    sessions, history, scheduler, r -> {}, null, null,
                    () -> TableRoom.TournamentClockInfo.NONE
            );
            room.seatPlayer("alice", "Alice", 0, 1000L);
            room.seatPlayer("bob", "Bob", 1, 1000L);
            room.startHandManual();

            var snap = room.snapshot();
            assertEquals(2, snap.seats().size());
            assertEquals(1, snap.handNumber());

            // Fold to end hand and verify history is stored
            String active = snap.seats().stream()
                    .filter(s -> s.seatIndex() == snap.activeSeat())
                    .findFirst().orElseThrow().playerId();
            room.applyPlayerAction(active, io.pokerplatform.engine.game.ActionType.FOLD, 0);

            var recent = history.findRecentSummaries("t-1", 10);
            assertEquals(1, recent.size());
            assertEquals(1, recent.get(0).handNumber());
            assertTrue(history.findReplay("t-1", 1).isPresent());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void spectatorsDoNotOccupySeatsAndJoiningIsOnlyAllowedBetweenHands() {
        ObjectMapper mapper = new ObjectMapper();
        PlayerSessionManager sessions = new PlayerSessionManager(mapper);
        InMemoryHandHistoryStore history = new InMemoryHandHistoryStore();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        try {
            TableConfig cfg = TableConfig.cashGame("t-2", 6, 10, 20, 1000);
            TableRoom room = new TableRoom(
                    "Arena Test", "CASH", null, cfg, false,
                    sessions, history, scheduler, r -> {}, null, null,
                    () -> TableRoom.TournamentClockInfo.NONE
            );
            room.seatPlayerBetweenHands("alice", "Alice", 0, 1000L);
            room.seatPlayerBetweenHands("bob", "Bob", 1, 1000L);

            room.addSpectator("spec-1");
            assertEquals(2, room.occupiedCount());
            assertFalse(room.isSeated("spec-1"));

            room.startHandManual();
            assertTrue(room.isHandInProgress());

            // Joining mid-hand must be rejected
            var ex = assertThrows(io.pokerplatform.engine.game.GameException.class,
                    () -> room.seatPlayerBetweenHands("spec-1", "Spectator", 2, 1000L));
            assertEquals("JOIN_ONLY_BETWEEN_HANDS", ex.code());
            assertEquals(2, room.occupiedCount());

            // Finish hand by folding
            String active = room.snapshot().seats().stream()
                    .filter(s -> s.seatIndex() == room.snapshot().activeSeat())
                    .findFirst().orElseThrow().playerId();
            room.applyPlayerAction(active, io.pokerplatform.engine.game.ActionType.FOLD, 0);
            assertFalse(room.isHandInProgress());

            // Between hands, spectator can now take an open seat
            int seat = room.seatPlayerBetweenHands("spec-1", "Spectator", 2, 1000L);
            assertEquals(2, seat);
            assertTrue(room.isSeated("spec-1"));
            assertEquals(3, room.occupiedCount());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void tableRoomTracksHudStatsAndSupportsBotAddRemoveMidHand() {
        ObjectMapper mapper = new ObjectMapper();
        PlayerSessionManager sessions = new PlayerSessionManager(mapper);
        InMemoryHandHistoryStore history = new InMemoryHandHistoryStore();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        try {
            TableConfig cfg = TableConfig.cashGame("t-hud", 6, 10, 20, 1000);
            TableRoom room = new TableRoom(
                    "HUD Test", "CASH", null, cfg, false,
                    sessions, history, scheduler, r -> {}, null, null,
                    () -> TableRoom.TournamentClockInfo.NONE
            );
            room.seatPlayer("human", "Alice", 0, 1000L);
            var bot1 = room.addBot("BALANCED", 1, 1000L);
            room.startHandManual();
            assertTrue(room.isHandInProgress());

            // Adding a bot while a hand is running succeeds and waits for the next hand
            var bot2 = room.addBot("TAG", 2, 1000L);
            assertEquals(3, room.occupiedCount());
            assertNotNull(bot2);

            // Removing bot1 while the hand is running completes the hand cleanly
            room.removeBotBySeat(1);
            assertFalse(room.isHandInProgress());
            assertEquals(2, room.occupiedCount());
            assertNull(room.getBot(bot1.id()));

            // Stats include both current players and departed bot1 who played the hand
            var stats = room.playerStatsSnapshot();
            var humanStats = stats.stream().filter(s -> s.playerId().equals("human")).findFirst().orElseThrow();
            var bot1Stats = stats.stream().filter(s -> s.playerId().equals(bot1.id())).findFirst().orElseThrow();
            var bot2Stats = stats.stream().filter(s -> s.playerId().equals(bot2.id())).findFirst().orElseThrow();
            assertEquals(1, humanStats.handsPlayed());
            assertEquals(1, humanStats.handsWon());
            assertEquals(1, bot1Stats.handsPlayed());
            assertEquals(0, bot2Stats.handsPlayed());
            assertTrue(humanStats.bbPer100() > 0);
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void platformDeletesCashTableCleanly() {
        ObjectMapper mapper = new ObjectMapper();
        PlayerSessionManager sessions = new PlayerSessionManager(mapper);
        InMemoryGameTableRepository tables = new InMemoryGameTableRepository();
        InMemoryTournamentRepository tournaments = new InMemoryTournamentRepository();
        InMemoryHandHistoryStore history = new InMemoryHandHistoryStore();
        PokerPlatformService service = new PokerPlatformService(sessions, tables, tournaments, history);

        try {
            service.seedDemoLobby();
            int initialCount = tables.findAll().size();
            TableRoom target = tables.findAll().iterator().next();
            service.deleteCashTableInternal(target);

            assertEquals(initialCount - 1, tables.findAll().size());
            assertTrue(tables.findById(target.tableId()).isEmpty());
        } finally {
            service.shutdown();
        }
    }
}
