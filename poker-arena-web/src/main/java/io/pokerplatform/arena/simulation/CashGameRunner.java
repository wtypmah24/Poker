package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.model.SimulationSummary.BotSimulationStats;
import io.pokerplatform.arena.model.SimulationSummary.ChartSeries;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.simulation.DatasetCollector.PendingDecision;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.stats.TelemetryTracker;
import io.pokerplatform.nn.NeuralPokerBot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Executes Cash Game simulations via {@link TableEngine} and aggregates HUD metrics and chip trajectories.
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

        validateBankrolls(profiles, useBotBankroll ? bb * 2 : defaultStack);

        Random rng = new Random(masterSeed);
        Map<String, PokerBot> botMap = new LinkedHashMap<>();
        Map<String, Long> startBankroll = new HashMap<>();
        Map<String, Long> invested = new HashMap<>();
        TelemetryTracker tracker = new TelemetryTracker();
        for (BotProfile p : profiles) {
            tracker.registerPlayer(p.id(), p.name());
        }

        TableConfig config = TableConfig.cashGame("arena-cash", profiles.size(), sb, bb, defaultStack);
        TableEngine engine = new TableEngine(config);

        for (int i = 0; i < profiles.size(); i++) {
            BotProfile p = profiles.get(i);
            long seatStack = useBotBankroll ? p.bankroll() : defaultStack;
            botMap.put(p.id(), botFactory.create(p, rng.nextLong()));
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), seatStack);
            engine.seatPlayer(i, p.id(), p.name(), seatStack, true);
        }
        engine.drainEvents();

        List<String> chartLabels = new ArrayList<>();
        Map<String, List<Long>> seriesData = new LinkedHashMap<>();
        for (BotProfile p : profiles) {
            seriesData.put(p.id(), new ArrayList<>(List.of(0L)));
        }
        chartLabels.add("0");

        int sampleStep = Math.max(1, handCount / MAX_CHART_POINTS);
        int actualHands = 0;
        DatasetCollector collector = new DatasetCollector(profiles);
        long startNs = System.nanoTime();

        for (int h = 1; h <= handCount; h++) {
            if (autoRebuy) {
                for (var seat : engine.getSnapshot().seats()) {
                    if (seat.stack() < bb * 2) {
                        engine.rebuy(seat.playerId(), defaultStack);
                        invested.merge(seat.playerId(), defaultStack, Long::sum);
                    }
                }
            }

            if (!engine.canStartHand()) {
                break;
            }

            Map<String, Long> preHandStacks = SimulationAnalytics.snapshotStacks(engine);
            engine.startHand(rng.nextLong());
            actualHands++;

            List<PendingDecision> decisions = collector.isEnabled() ? new ArrayList<>() : null;
            HandRunner.playCurrentHand(engine, botMap, decisions, collector.tracker());

            List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                    ? engine.getSnapshot().winnerIds()
                    : List.of();
            tracker.recordWinners(winners);

            List<GameEvent> handEvents = engine.drainEvents();
            tracker.consumeHandEvents(actualHands, bb, handEvents, winners);
            collector.finishHand(
                    actualHands, bb, preHandStacks, SimulationAnalytics.snapshotStacks(engine),
                    handEvents, winners, decisions
            );
            for (PokerBot b : botMap.values()) {
                if (b instanceof NeuralPokerBot nb) {
                    nb.observeHandEvents(bb, handEvents);
                }
            }

            if (h % sampleStep == 0 || h == handCount || !engine.canStartHand()) {
                chartLabels.add("#" + h);
                Map<String, Long> stacksNow = SimulationAnalytics.snapshotStacks(engine);
                for (BotProfile p : profiles) {
                    long net = stacksNow.getOrDefault(p.id(), 0L) - invested.get(p.id());
                    seriesData.get(p.id()).add(net);
                }
            }
        }

        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = actualHands / (elapsedMs / 1000.0);

        Map<String, Long> finalStacks = SimulationAnalytics.snapshotStacks(engine);
        List<BotSimulationStats> standings = buildStandings(
                profiles, tracker, startBankroll, invested, finalStacks, actualHands, bb
        );

        List<ChartSeries> chartSeries = profiles.stream()
                .map(p -> new ChartSeries(p.id(), p.name(), p.type(), seriesData.get(p.id())))
                .toList();

        double sdPct = actualHands == 0 ? 0.0
                : SimulationAnalytics.round2((tracker.totalShowdowns() * 100.0) / actualHands);
        List<String> highlights = buildHighlights(standings, actualHands, tracker.totalShowdowns(), sdPct);

        datasetRepository.save(
                collector.buildSummary(simId, "CASH", sb, bb, actualHands, tracker.totalShowdowns(), profiles),
                collector.samples()
        );

        return new SimulationSummary(
                simId,
                "CASH",
                System.currentTimeMillis(),
                elapsedMs,
                SimulationAnalytics.round2(hps),
                actualHands,
                0,
                tracker.totalShowdowns(),
                sdPct,
                sb,
                bb,
                defaultStack,
                "CASH",
                masterSeed,
                standings,
                chartLabels,
                "Net Chips Won",
                chartSeries,
                SimulationAnalytics.toCategoryStats(tracker),
                SimulationAnalytics.toBigPotEntries(tracker),
                SimulationAnalytics.collectNeuralReads(botMap, profiles),
                highlights
        );
    }

    private static void validateBankrolls(List<BotProfile> profiles, long minNeeded) {
        for (BotProfile p : profiles) {
            if (p.bankroll() < minNeeded) {
                throw new IllegalArgumentException(
                        "Bot \"" + p.name() + "\" has insufficient bankroll (" + p.bankroll()
                                + "). Minimum required: " + minNeeded + ". Please top up its bankroll."
                );
            }
        }
    }

    private static List<BotSimulationStats> buildStandings(
            List<BotProfile> profiles,
            TelemetryTracker tracker,
            Map<String, Long> startBankroll,
            Map<String, Long> invested,
            Map<String, Long> finalStacks,
            int totalHands,
            long bb
    ) {
        List<BotSimulationStats> standings = new ArrayList<>(profiles.size());
        for (BotProfile p : profiles) {
            long inv = invested.get(p.id());
            long fin = finalStacks.getOrDefault(p.id(), 0L);
            long net = fin - inv;
            int hp = tracker.handsPlayed(p.id());
            int hw = tracker.handsWon(p.id());
            double winPct = hp == 0 ? 0.0 : (hw * 100.0) / hp;
            double bb100 = totalHands == 0 ? 0.0 : ((double) net / bb) * (100.0 / totalHands);
            double roi = inv == 0 ? 0.0 : (net * 100.0) / inv;

            long prevBr = startBankroll.get(p.id());
            p.recordSimulation(net, hp, hw, 0, 0, 0);

            standings.add(SimulationAnalytics.toBotStats(
                    tracker.statsFor(p.id(), p.name()), p, prevBr, p.bankroll(), inv, fin, net,
                    SimulationAnalytics.round2(bb100),
                    SimulationAnalytics.round2(roi),
                    SimulationAnalytics.round2(winPct),
                    0, 0, 0.0, 0, 0.0, 0.0
            ));
        }
        standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());
        return standings;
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