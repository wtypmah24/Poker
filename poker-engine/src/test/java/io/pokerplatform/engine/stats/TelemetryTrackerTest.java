package io.pokerplatform.engine.stats;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TelemetryTrackerTest {

    @Test
    void computesPreflopPostflopStreetAndBb100StatsAccurately() {
        TelemetryTracker tracker = new TelemetryTracker();
        tracker.registerPlayer("alice", "Alice");
        tracker.registerPlayer("bob", "Bob");

        List<GameEvent> events = List.of(
                new GameEvent.HandStarted(1, 1, 42L, 0, 0, 1, 10, 20, 0, List.of("alice", "bob")),
                new GameEvent.BlindPosted(2, 1, "alice", "SB", 10, false),
                new GameEvent.BlindPosted(3, 1, "bob", "BB", 20, false),
                // Preflop: Alice raises to 60 (PFR), Bob 3-bets to 180 (3-Bet), Alice calls 120
                new GameEvent.PlayerActed(4, 1, GamePhase.PRE_FLOP, "alice", ActionType.RAISE, 50, 60, 940, false, true),
                new GameEvent.PlayerActed(5, 1, GamePhase.PRE_FLOP, "bob", ActionType.RAISE, 160, 180, 820, false, true),
                new GameEvent.PlayerActed(6, 1, GamePhase.PRE_FLOP, "alice", ActionType.CALL, 120, 180, 820, false, false),
                // Flop: Bob c-bets 100, Alice calls 100
                new GameEvent.StreetDealt(7, 1, GamePhase.FLOP,
                        List.of(Card.fromCode("As"), Card.fromCode("Kd"), Card.fromCode("7c")),
                        List.of(Card.fromCode("As"), Card.fromCode("Kd"), Card.fromCode("7c"))),
                new GameEvent.PlayerActed(8, 1, GamePhase.FLOP, "bob", ActionType.BET, 100, 100, 720, false, true),
                new GameEvent.PlayerActed(9, 1, GamePhase.FLOP, "alice", ActionType.CALL, 100, 100, 720, false, false),
                // Turn: both check
                new GameEvent.StreetDealt(10, 1, GamePhase.TURN,
                        List.of(Card.fromCode("2h")),
                        List.of(Card.fromCode("As"), Card.fromCode("Kd"), Card.fromCode("7c"), Card.fromCode("2h"))),
                new GameEvent.PlayerActed(11, 1, GamePhase.TURN, "bob", ActionType.CHECK, 0, 0, 720, false, false),
                new GameEvent.PlayerActed(12, 1, GamePhase.TURN, "alice", ActionType.CHECK, 0, 0, 720, false, false),
                // River: Bob bets 200, Alice calls 200
                new GameEvent.StreetDealt(13, 1, GamePhase.RIVER,
                        List.of(Card.fromCode("3s")),
                        List.of(Card.fromCode("As"), Card.fromCode("Kd"), Card.fromCode("7c"), Card.fromCode("2h"), Card.fromCode("3s"))),
                new GameEvent.PlayerActed(14, 1, GamePhase.RIVER, "bob", ActionType.BET, 200, 200, 520, false, true),
                new GameEvent.PlayerActed(15, 1, GamePhase.RIVER, "alice", ActionType.CALL, 200, 200, 520, false, false),
                new GameEvent.ShowdownRevealed(16, 1, "bob",
                        List.of(Card.fromCode("Ah"), Card.fromCode("Ad")), HandCategory.THREE_OF_A_KIND, "Three Aces",
                        List.of(Card.fromCode("Ah"), Card.fromCode("Ad"), Card.fromCode("As"), Card.fromCode("Kd"), Card.fromCode("7c")), 300),
                new GameEvent.ShowdownRevealed(17, 1, "alice",
                        List.of(Card.fromCode("Kh"), Card.fromCode("Kc")), HandCategory.THREE_OF_A_KIND, "Three Kings",
                        List.of(Card.fromCode("Kh"), Card.fromCode("Kc"), Card.fromCode("Kd"), Card.fromCode("As"), Card.fromCode("7c")), 200),
                new GameEvent.PotAwarded(18, 1, 0, 960, "bob", 960, "Three Aces"),
                new GameEvent.HandCompleted(19, 1, 960, true, List.of("bob"))
        );

        tracker.recordWinners(List.of("bob"));
        tracker.consumeHandEvents(1, 20, events, List.of("bob"));

        HudStats bob = tracker.statsFor("bob", "Bob");
        assertEquals(1, bob.handsPlayed());
        assertEquals(1, bob.handsWon());
        assertEquals(480L, bob.netChips());
        assertEquals(2400.0, bob.bbPer100()); // +24 BB in 1 hand = +2400 BB/100
        assertEquals(100.0, bob.vpipPercent());
        assertEquals(100.0, bob.pfrPercent());
        assertEquals(100.0, bob.threeBetPercent());
        assertEquals(3.0, bob.aggressionFactor()); // 3 aggro, 0 calls
        assertEquals(100.0, bob.wtsdPercent());
        assertEquals(100.0, bob.wsdPercent());
        assertEquals(100.0, bob.wwsfPercent());
        assertEquals(100.0, bob.cbetFlopPercent());
        assertEquals(100.0, bob.flopAfqPercent());
        assertEquals(0.0, bob.turnAfqPercent());
        assertEquals(100.0, bob.riverAfqPercent());

        HudStats alice = tracker.statsFor("alice", "Alice");
        assertEquals(-480L, alice.netChips());
        assertEquals(-2400.0, alice.bbPer100());
        assertEquals(100.0, alice.vpipPercent());
        assertEquals(100.0, alice.pfrPercent());
        assertEquals(0.0, alice.foldToCbetFlopPercent());
        assertEquals(0.0, alice.foldToRiverBetPercent());
        assertEquals(100.0, alice.wtsdPercent());
        assertEquals(0.0, alice.wsdPercent());
        assertEquals(0.0, alice.wwsfPercent());
    }

    @Test
    void tracksFoldToCbetAndFoldToRiverBet() {
        TelemetryTracker tracker = new TelemetryTracker();
        tracker.registerPlayer("hero", "Hero");
        tracker.registerPlayer("villain", "Villain");

        List<GameEvent> hand1 = List.of(
                new GameEvent.HandStarted(1, 1, 1L, 0, 0, 1, 10, 20, 0, List.of("hero", "villain")),
                new GameEvent.BlindPosted(2, 1, "hero", "SB", 10, false),
                new GameEvent.BlindPosted(3, 1, "villain", "BB", 20, false),
                new GameEvent.PlayerActed(4, 1, GamePhase.PRE_FLOP, "hero", ActionType.RAISE, 40, 50, 950, false, true),
                new GameEvent.PlayerActed(5, 1, GamePhase.PRE_FLOP, "villain", ActionType.CALL, 30, 50, 950, false, false),
                new GameEvent.StreetDealt(6, 1, GamePhase.FLOP,
                        List.of(Card.fromCode("Qs"), Card.fromCode("Jd"), Card.fromCode("4c")),
                        List.of(Card.fromCode("Qs"), Card.fromCode("Jd"), Card.fromCode("4c"))),
                new GameEvent.PlayerActed(7, 1, GamePhase.FLOP, "hero", ActionType.BET, 50, 50, 900, false, true),
                new GameEvent.PlayerActed(8, 1, GamePhase.FLOP, "villain", ActionType.FOLD, 0, 0, 950, false, false),
                new GameEvent.UncalledBetReturned(9, 1, "hero", 50),
                new GameEvent.PotAwarded(10, 1, 0, 100, "hero", 100, "Opponents folded"),
                new GameEvent.HandCompleted(11, 1, 100, false, List.of("hero"))
        );

        tracker.recordWinners(List.of("hero"));
        tracker.consumeHandEvents(1, 20, hand1, List.of("hero"));

        HudStats hero = tracker.statsFor("hero", "Hero");
        HudStats villain = tracker.statsFor("villain", "Villain");
        assertEquals(100.0, hero.cbetFlopPercent());
        assertEquals(100.0, villain.foldToCbetFlopPercent());
        assertEquals(50L, hero.netChips());
        assertEquals(-50L, villain.netChips());
        assertEquals(250.0, hero.bbPer100());
        assertEquals(-250.0, villain.bbPer100());
    }
}
