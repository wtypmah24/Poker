package io.pokerplatform.bots;

import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.view.PlayerView;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArenaRunnerTest {

    @Test
    void runsHeadlessThousandHandSimulationWithZeroInfrastructure() {
        List<PokerBot> bots = List.of(
                new RuleBasedBot("b1", "Atlas [TAG]", RuleBasedBot.Profile.TAG, 11L),
                new RuleBasedBot("b2", "Nova [LAG]", RuleBasedBot.Profile.LAG, 22L),
                new RuleBasedBot("b3", "Vega [BALANCED]", RuleBasedBot.Profile.BALANCED, 33L),
                new RandomBot("b4", "Rando-1", 44L),
                new RandomBot("b5", "Rando-2", 55L),
                new RandomBot("b6", "Rando-3", 66L)
        );

        ArenaRunner.ArenaResult result = ArenaRunner.simulateCashHands(bots, 10, 20, 2000, 1000, 2026L);
        assertEquals(1000, result.handsPlayed());
        assertEquals(6, result.standings().size());
        assertTrue(result.handsPerSecond() > 50, "Engine simulation should be fast, got " + result.handsPerSecond());

        long sumNet = result.standings().stream().mapToLong(ArenaRunner.BotStats::netChips).sum();
        assertEquals(0L, sumNet, "Zero-sum net chips invariant must hold across all bots");
    }

    @Test
    void botsNeverSeeOpponentsHoleCardsInPlayerView() {
        TableEngine engine = new TableEngine(TableConfig.cashGame("fair", 2, 10, 20, 1000));
        engine.seatPlayer(0, "bot1", "Bot1", 1000, true);
        engine.seatPlayer(1, "bot2", "Bot2", 1000, true);
        engine.startHand(101L);

        PokerBot spy = new PokerBot() {
            @Override public String id() { return engine.activePlayerId(); }
            @Override public String name() { return "Spy"; }
            @Override public String style() { return "SPY"; }
            @Override public io.pokerplatform.engine.game.PlayerAction decide(PlayerView view) {
                for (var seat : view.seats()) {
                    if (!seat.playerId().equals(id())) {
                        assertTrue(seat.holeCards().isEmpty(), "Bot must never receive opponent cards");
                    }
                }
                return view.legalActions().canCheck()
                        ? io.pokerplatform.engine.game.PlayerAction.check(id())
                        : io.pokerplatform.engine.game.PlayerAction.call(id());
            }
        };

        var action = spy.decide(engine.getPlayerView(spy.id()));
        assertTrue(action.type() == ActionType.CALL || action.type() == ActionType.CHECK);
    }
}
