package io.pokerplatform.engine.game;

import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.view.HandReplay;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class TableEngineTest {

    private static long totalChips(TableEngine engine) {
        return engine.getSnapshot().seats().stream().mapToLong(s -> s.stack()).sum()
                + (engine.phase() == GamePhase.HAND_COMPLETE ? 0 : engine.getSnapshot().totalPot());
    }

    @Test
    void headsUpAssignsButtonAsSmallBlindAndActsFirstPreflopThenSecondPostflop() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("hu", 2, 10, 20, 1000));
        engine.seatPlayer(0, "p1", "Alice", 1000, false);
        engine.seatPlayer(1, "p2", "Bob", 1000, false);
        engine.startHand(42L);

        PlayerView view = engine.getPlayerView("p1");
        assertEquals(GamePhase.PRE_FLOP, view.phase());
        assertEquals(view.buttonSeat(), view.smallBlindSeat());
        assertNotEquals(view.smallBlindSeat(), view.bigBlindSeat());
        // SB/Button acts first preflop
        assertEquals(view.smallBlindSeat(), view.activeSeat());

        String sbId = engine.activePlayerId();
        String bbId = sbId.equals("p1") ? "p2" : "p1";

        engine.applyAction(PlayerAction.call(sbId));
        assertEquals(GamePhase.PRE_FLOP, engine.phase());
        assertEquals(bbId, engine.activePlayerId());

        engine.applyAction(PlayerAction.check(bbId));
        assertEquals(GamePhase.FLOP, engine.phase());
        // BB acts first postflop in heads-up
        assertEquals(bbId, engine.activePlayerId());
        assertEquals(2000, totalChips(engine));
    }

    @Test
    void playerViewNeverLeaksOpponentsHoleCardsBeforeShowdown() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("sec", 6, 10, 20, 1000));
        engine.seatPlayer(0, "p1", "Alice", 1000, false);
        engine.seatPlayer(1, "p2", "Bob", 1000, false);
        engine.seatPlayer(2, "p3", "Carol", 1000, false);
        engine.startHand(99L);

        PlayerView aliceView = engine.getPlayerView("p1");
        assertEquals(2, aliceView.myHoleCards().size());
        assertNotNull(aliceView.myCurrentHand());
        for (SeatView seat : aliceView.seats()) {
            if (seat.playerId().equals("p1")) {
                assertEquals(2, seat.holeCards().size());
            } else {
                assertTrue(seat.holeCards().isEmpty(), "Opponent cards leaked to Alice!");
                assertTrue(seat.hasHoleCards());
            }
        }

        PlayerView spectatorView = engine.getPlayerView(null);
        assertTrue(spectatorView.myHoleCards().isEmpty());
        assertNull(spectatorView.myCurrentHand());
        for (SeatView seat : spectatorView.seats()) {
            assertTrue(seat.holeCards().isEmpty(), "Cards leaked to spectator!");
        }
    }

    @Test
    void incompleteShortAllInRaiseDoesNotReopenBetting() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("inc", 6, 10, 20, 1000));
        engine.seatPlayer(0, "p1", "P1", 1000, false);
        engine.seatPlayer(1, "p2", "P2", 1000, false);
        engine.seatPlayer(2, "p3", "Short", 130, false);
        engine.startHand(7L);

        // Button=0 (P1), SB=1 (P2), BB=2 (Short, 130)
        // Wait: 3 players -> first to act is after BB = seat 0 (P1)
        assertEquals("p1", engine.activePlayerId());
        // P1 raises to 100 (full raise increment = 80, min next full raise = 180)
        engine.applyAction(PlayerAction.raise("p1", 100));
        // P2 calls 100
        engine.applyAction(PlayerAction.call("p2"));
        // Short (seat 2) goes all-in for 130 (increment = 30 < 80, incomplete raise!)
        engine.applyAction(PlayerAction.allIn("p3"));

        // P1 already acted and faced the previous full raise -> cannot re-raise!
        assertEquals("p1", engine.activePlayerId());
        LegalActions p1Legal = engine.getLegalActions("p1");
        assertTrue(p1Legal.canFold());
        assertTrue(p1Legal.canCall());
        assertEquals(30, p1Legal.callAmount());
        assertFalse(p1Legal.canRaise(), "Incomplete short all-in must NOT reopen betting for P1");
        assertThrows(GameException.class, () -> engine.applyAction(PlayerAction.raise("p1", 210)));

        // P1 calls 30, P2 calls 30 -> proceeds cleanly to flop with side pot eligibility intact
        engine.applyAction(PlayerAction.call("p1"));
        engine.applyAction(PlayerAction.call("p2"));
        assertEquals(GamePhase.FLOP, engine.phase());
        assertEquals(2130, totalChips(engine));
    }

    @Test
    void returnsUncalledBetWhenEveryoneFoldsAndConservesChips() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("unc", 6, 10, 20, 1000));
        engine.seatPlayer(0, "p1", "Alice", 1000, false);
        engine.seatPlayer(1, "p2", "Bob", 1000, false);
        engine.startHand(123L);
        engine.drainEvents();

        String first = engine.activePlayerId();
        String second = first.equals("p1") ? "p2" : "p1";

        engine.applyAction(PlayerAction.raise(first, 500));
        engine.applyAction(PlayerAction.fold(second));

        assertEquals(GamePhase.HAND_COMPLETE, engine.phase());
        List<GameEvent> events = engine.drainEvents();
        assertTrue(events.stream().anyMatch(e -> e instanceof GameEvent.UncalledBetReturned));
        assertEquals(2000, totalChips(engine));
        assertEquals(1020, engine.getSnapshot().seats().stream()
                .filter(s -> s.playerId().equals(first)).findFirst().orElseThrow().stack());
    }

    @Test
    void eliminatesBustedPlayersInTournamentAndSupportsRebuyInCashGame() {
        TableEngine tourney = new TableEngine(TableConfig.tournament("sng", 2, 10, 20, 0, 100));
        tourney.seatPlayer(0, "p1", "P1", 100, false);
        tourney.seatPlayer(1, "p2", "P2", 100, false);
        tourney.startHand(55L);

        String a = tourney.activePlayerId();
        String b = a.equals("p1") ? "p2" : "p1";
        tourney.applyAction(PlayerAction.allIn(a));
        tourney.applyAction(PlayerAction.call(b));

        assertEquals(GamePhase.HAND_COMPLETE, tourney.phase());
        assertEquals(200, totalChips(tourney));
        assertThrows(GameException.class, () -> tourney.rebuy("p1", 100));

        // Cash game allows rebuy
        TableEngine cash = new TableEngine(TableConfig.cashGame("cash", 2, 10, 20, 100));
        cash.seatPlayer(0, "p1", "P1", 100, false);
        cash.seatPlayer(1, "p2", "P2", 100, false);
        cash.rebuy("p1", 50);
        assertEquals(150, cash.getSnapshot().seats().get(0).stack());
    }

    @Test
    void deterministicReplayProducesIdenticalEvents() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("rep", 4, 10, 20, 500));
        engine.seatPlayer(0, "p1", "P1", 500, false);
        engine.seatPlayer(1, "p2", "P2", 500, false);
        engine.seatPlayer(2, "p3", "P3", 500, false);
        engine.startHand(2026L);

        Random rng = new Random(1337L);
        playRandomHand(engine, rng);

        HandReplay replay = engine.lastHandReplay();
        assertNotNull(replay);
        assertFalse(replay.events().isEmpty());

        List<GameEvent> replayedEvents = HandReplay.replay(replay);
        assertEquals(replay.events().size(), replayedEvents.size());
        for (int i = 0; i < replay.events().size(); i++) {
            assertEquals(replay.events().get(i), replayedEvents.get(i));
        }
    }

    @Test
    void rejectsIllegalActionsAuthoritatively() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("ill", 2, 10, 20, 500));
        engine.seatPlayer(0, "p1", "P1", 500, false);
        engine.seatPlayer(1, "p2", "P2", 500, false);
        engine.startHand(1L);

        String active = engine.activePlayerId();
        String other = active.equals("p1") ? "p2" : "p1";

        assertThrows(GameException.class, () -> engine.applyAction(PlayerAction.call(other)));
        assertThrows(GameException.class, () -> engine.applyAction(PlayerAction.check(active)));
        assertThrows(GameException.class, () -> engine.applyAction(PlayerAction.bet(active, 40)));
        assertThrows(GameException.class, () -> engine.applyAction(PlayerAction.raise(active, 30))); // below min raise 40
    }

    @Test
    void addingAndRemovingBotMidHandConservesChipsAndContinuesCleanly() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("mid", 6, 10, 20, 1000));
        engine.seatPlayer(0, "human", "Alice", 1000, false);
        engine.seatPlayer(1, "bot1", "Bot1", 1000, true);
        engine.startHand(77L);

        // Add another bot while hand is running -> sits out current hand
        engine.seatPlayer(2, "bot2", "Bot2", 1000, true);
        var bot2Seat = engine.getSnapshot().seats().stream()
                .filter(s -> s.playerId().equals("bot2")).findFirst().orElseThrow();
        assertEquals(PlayerStatus.SITTING_OUT, bot2Seat.status());

        // Remove bot1 (who already posted a blind) mid-hand -> dead money awarded to human
        long returned = engine.removePlayer("bot1");
        assertEquals(GamePhase.HAND_COMPLETE, engine.phase());
        long humanStack = engine.getSnapshot().seats().stream()
                .filter(s -> s.playerId().equals("human")).findFirst().orElseThrow().stack();
        long bot2Stack = engine.getSnapshot().seats().stream()
                .filter(s -> s.playerId().equals("bot2")).findFirst().orElseThrow().stack();
        assertEquals(3000L, returned + humanStack + bot2Stack, "Chips must be conserved when removing a bot mid-hand");

        // Next hand starts cleanly with human and newly added bot2
        engine.startHand(78L);
        assertEquals(GamePhase.PRE_FLOP, engine.phase());
        assertEquals(2, engine.getSnapshot().seats().stream().filter(s -> s.status().isInHand()).count());
    }

    @Test
    void stressTestOneThousandHandsConservesChipsExactly() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("stress", 6, 10, 20, 1000));
        for (int i = 0; i < 6; i++) {
            engine.seatPlayer(i, "p" + i, "Player" + i, 1000, false);
        }
        long expectedTotal = 6000L;
        Random rng = new Random(987654321L);

        for (int h = 0; h < 1000; h++) {
            // Rebuy busted players
            for (var seat : engine.getSnapshot().seats()) {
                if (seat.stack() == 0) {
                    engine.rebuy(seat.playerId(), 1000);
                    expectedTotal += 1000;
                }
            }
            engine.startHand(rng.nextLong());
            playRandomHand(engine, rng);
            assertEquals(GamePhase.HAND_COMPLETE, engine.phase());
            assertEquals(expectedTotal, totalChips(engine), "Chip leak detected on hand " + h);
        }
    }

    private static void playRandomHand(TableEngine engine, Random rng) {
        int guard = 0;
        while (engine.phase().isBettingPhase()) {
            assertTrue(++guard < 200, "Betting round failed to terminate");
            String pid = engine.activePlayerId();
            LegalActions legal = engine.getLegalActions(pid);
            int roll = rng.nextInt(100);
            if (roll < 20 && legal.canFold()) {
                engine.applyAction(PlayerAction.fold(pid));
            } else if (roll < 55 && legal.canCheck()) {
                engine.applyAction(PlayerAction.check(pid));
            } else if (roll < 80 && legal.canCall()) {
                engine.applyAction(PlayerAction.call(pid));
            } else if (roll < 90 && legal.canBet()) {
                long amt = legal.minBet() + (legal.maxBet() > legal.minBet() ? rng.nextInt((int) Math.min(200, legal.maxBet() - legal.minBet())) : 0);
                engine.applyAction(PlayerAction.bet(pid, amt));
            } else if (roll < 96 && legal.canRaise()) {
                long amt = legal.minRaise() + (legal.maxRaise() > legal.minRaise() ? rng.nextInt((int) Math.min(200, legal.maxRaise() - legal.minRaise())) : 0);
                engine.applyAction(PlayerAction.raise(pid, amt));
            } else if (legal.canAllIn()) {
                engine.applyAction(PlayerAction.allIn(pid));
            } else if (legal.canCheck()) {
                engine.applyAction(PlayerAction.check(pid));
            } else if (legal.canCall()) {
                engine.applyAction(PlayerAction.call(pid));
            } else {
                engine.applyAction(PlayerAction.fold(pid));
            }
        }
    }
}
