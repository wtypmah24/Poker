package io.pokerplatform.bots;

import io.pokerplatform.engine.game.GamePhase;
import java.util.stream.Collectors;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.view.PlayerView;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Headless high-speed simulation runner — foundation for the future AI Arena.
 * Runs automated bot-vs-bot matches directly against {@link TableEngine} with zero web or Spring overhead.
 */
public final class ArenaRunner {
    public record BotStats(
            String botId,
            String botName,
            String style,
            long netChips,
            double bbPer100,
            int handsWon
    ) {
    }

    public record ArenaResult(
            int handsPlayed,
            long elapsedMillis,
            double handsPerSecond,
            List<BotStats> standings
    ) {
    }

    private ArenaRunner() {
    }

    /**
     * Plays {@code handCount} cash-game hands among the provided bots with automatic rebuys when busted.
     */
    public static ArenaResult simulateCashHands(
            List<PokerBot> bots,
            long smallBlind,
            long bigBlind,
            long startingStack,
            int handCount,
            long masterSeed
    ) {
        if (bots.size() < 2 || bots.size() > 10) {
            throw new IllegalArgumentException("Arena simulation requires 2 to 10 bots");
        }
        TableConfig config = TableConfig.cashGame(
                "arena-sim",
                bots.size(),
                smallBlind,
                bigBlind,
                startingStack
        );
        TableEngine engine = new TableEngine(config);

        Map<String, PokerBot> botById = new HashMap<>();
        Map<String, Long> invested = new HashMap<>();
        Map<String, Integer> handsWon = new HashMap<>();

        for (int i = 0; i < bots.size(); i++) {
            PokerBot bot = bots.get(i);
            botById.put(bot.id(), bot);
            invested.put(bot.id(), startingStack);
            handsWon.put(bot.id(), 0);
            engine.seatPlayer(i, bot.id(), bot.name(), startingStack, true);
        }

        Random rng = new Random(masterSeed);
        long startNs = System.nanoTime();

        for (int h = 0; h < handCount; h++) {
            for (var seat : engine.getSnapshot().seats()) {
                if (seat.stack() < bigBlind * 2) {
                    engine.rebuy(seat.playerId(), startingStack);
                    invested.merge(seat.playerId(), startingStack, Long::sum);
                }
            }

            engine.startHand(rng.nextLong());
            while (engine.phase().isBettingPhase()) {
                String activeId = engine.activePlayerId();
                PokerBot bot = botById.get(activeId);
                PlayerView view = engine.getPlayerView(activeId);
                PlayerAction action = bot.decide(view);
                engine.applyAction(action);
            }

            if (engine.phase() == GamePhase.HAND_COMPLETE) {
                for (String winnerId : engine.getSnapshot().winnerIds()) {
                    handsWon.merge(winnerId, 1, Integer::sum);
                }
            }
            engine.drainEvents();
        }

        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = handCount / (elapsedMs / 1000.0);

        Map<String, Long> finalStacks = new HashMap<>();
        for (var seat : engine.getSnapshot().seats()) {
            finalStacks.put(seat.playerId(), seat.stack());
        }

        List<BotStats> stats = bots.stream()
                .map(b -> {
                    long net = finalStacks.getOrDefault(b.id(), 0L) - invested.getOrDefault(b.id(), 0L);
                    double bb100 = (handCount == 0) ? 0.0 : ((double) net / bigBlind) * (100.0 / handCount);
                    return new BotStats(b.id(), b.name(), b.style(), net, bb100, handsWon.getOrDefault(b.id(), 0));
                })
                .sorted((a, b) -> Long.compare(b.netChips(), a.netChips()))
                .collect(Collectors.toList());

        return new ArenaResult(handCount, elapsedMs, hps, stats);
    }
}
