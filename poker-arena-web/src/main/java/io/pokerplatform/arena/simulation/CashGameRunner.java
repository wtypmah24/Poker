package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.model.SimulationSummary.BotSimulationStats;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Executes Cash Game simulations via {@link TableEngine} with optional auto-rebuy and bankroll seating.
 */
final class CashGameRunner {
    private static final int MAX_CHART_POINTS = 60;

    private final BotFactory botFactory;
    private final DatasetRepository datasetRepository;

    CashGameRunner(BotFactory botFactory, DatasetRepository datasetRepository) {
        this.botFactory = botFactory;
        this.datasetRepository = datasetRepository;
    }

    SimulationSummary run(
            String simId,
            SimulationRequest req,
            List<BotProfile> profiles,
            long masterSeed
    ) {
        long sb = Math.max(1, req.smallBlind());
        long bb = Math.max(sb, req.bigBlind());
        long defaultStack = Math.max(bb * 2, req.startingStack());
        int handCount = Math.clamp(req.handCount(), 1, 20000);
        boolean autoRebuy = req.autoRebuy();
        boolean useBotBankroll = req.useBotBankroll();

        SimulationSession.validateBankrolls(profiles, useBotBankroll ? bb * 2 : defaultStack, "Cash Game");

        SimulationSession session = new SimulationSession(profiles, botFactory, masterSeed, "0", 0L);
        TableEngine engine = new TableEngine(TableConfig.cashGame("arena-cash", profiles.size(), sb, bb, defaultStack));

        for (int i = 0; i < profiles.size(); i++) {
            BotProfile p = profiles.get(i);
            long seatStack = useBotBankroll ? p.bankroll() : defaultStack;
            session.addInvested(p.id(), seatStack);
            engine.seatPlayer(i, p.id(), p.name(), seatStack, true);
        }
        engine.drainEvents();

        int sampleStep = Math.max(1, handCount / MAX_CHART_POINTS);
        int actualHands = 0;

        for (int h = 1; h <= handCount; h++) {
            if (autoRebuy) {
                for (var seat : engine.getSnapshot().seats()) {
                    if (seat.stack() < bb * 2) {
                        engine.rebuy(seat.playerId(), defaultStack);
                        session.addInvested(seat.playerId(), defaultStack);
                    }
                }
            }
            if (!engine.canStartHand()) {
                break;
            }

            actualHands++;
            session.playHand(engine, actualHands, bb);

            if (h % sampleStep == 0 || h == handCount || !engine.canStartHand()) {
                Map<String, Long> stacksNow = SimulationAnalytics.snapshotStacks(engine);
                session.recordChartPoint("#" + h, p -> stacksNow.getOrDefault(p.id(), 0L) - session.investedOf(p.id()));
            }
        }

        Map<String, Long> finalStacks = SimulationAnalytics.snapshotStacks(engine);
        List<BotSimulationStats> standings = new ArrayList<>(profiles.size());
        for (BotProfile p : profiles) {
            standings.add(session.recordAndBuildStat(
                    p, finalStacks.getOrDefault(p.id(), 0L), actualHands, bb,
                    0, 0, 0.0, 0, 0.0, 0.0
            ));
        }
        standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());

        List<String> highlights = buildHighlights(standings, actualHands, session.totalShowdowns(), session.showdownPercent(actualHands));
        return session.completeAndSaveDataset(
                datasetRepository, simId, "CASH", sb, bb, defaultStack, "CASH",
                actualHands, 0, "Net Chips Won", standings, highlights
        );
    }

    private static List<String> buildHighlights(
            List<BotSimulationStats> standings,
            int actualHands,
            int showdowns,
            double sdPct
    ) {
        List<String> highlights = new ArrayList<>();
        if (!standings.isEmpty()) {
            BotSimulationStats top = standings.getFirst();
            highlights.add("Chip Leader: " + top.botName() + " (" + SimulationAnalytics.formatSigned(top.netChips())
                    + ", " + top.bbPer100() + " BB/100)");
            BotSimulationStats mostWins = standings.stream()
                    .max(Comparator.comparingInt(BotSimulationStats::handsWon))
                    .orElse(top);
            highlights.add("Most Hands Won: " + mostWins.botName() + " (" + mostWins.handsWon()
                    + " hands, " + mostWins.handWinPercent() + "%)");
        }
        highlights.add("Hands Played: " + actualHands + " | Reached Showdown: " + showdowns + " (" + sdPct + "%)");
        return highlights;
    }
}