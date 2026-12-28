package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.model.SimulationSummary.BotSimulationStats;
import io.pokerplatform.arena.model.SimulationSummary.ChartSeries;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.simulation.DatasetCollector.PendingDecision;
import io.pokerplatform.bots.HandEventObserver;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.stats.TelemetryTracker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.ToLongFunction;

/**
 * Shared stateful context for a simulation run, encapsulating bot instantiation,
 * hand-level telemetry capture, dataset buffering, chart sampling, and summary assembly.
 */
final class SimulationSession {
    record HandOutcome(Map<String, Long> preHandStacks, List<GameEvent> events) {
    }

    private final List<BotProfile> profiles;
    private final long masterSeed;
    private final Random rng;
    private final Map<String, PokerBot> botMap = new LinkedHashMap<>();
    private final Map<String, Long> startBankroll = new HashMap<>();
    private final Map<String, Long> invested = new HashMap<>();
    private final TelemetryTracker tracker = new TelemetryTracker();
    private final DatasetCollector collector;
    private final List<String> chartLabels = new ArrayList<>();
    private final Map<String, List<Long>> seriesData = new LinkedHashMap<>();
    private final long startNs;

    SimulationSession(
            List<BotProfile> profiles,
            BotFactory botFactory,
            long masterSeed,
            String initialChartLabel,
            long initialChartValue
    ) {
        this.profiles = profiles;
        this.masterSeed = masterSeed;
        this.rng = new Random(masterSeed);
        this.collector = new DatasetCollector(profiles);
        this.chartLabels.add(initialChartLabel);

        for (BotProfile p : profiles) {
            tracker.registerPlayer(p.id(), p.name());
            botMap.put(p.id(), botFactory.create(p, rng.nextLong()));
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), 0L);
            seriesData.put(p.id(), new ArrayList<>(List.of(initialChartValue)));
        }
        this.startNs = System.nanoTime();
    }

    static void validateBankrolls(List<BotProfile> profiles, long minRequired, String contextLabel) {
        for (BotProfile p : profiles) {
            if (p.bankroll() < minRequired) {
                throw new IllegalArgumentException(
                        "Bot \"" + p.name() + "\" has insufficient bankroll (" + p.bankroll()
                                + ") for " + contextLabel + " (minimum required: " + minRequired + ")."
                );
            }
        }
    }

    void addInvested(String playerId, long amount) {
        invested.merge(playerId, amount, Long::sum);
    }

    long investedOf(String playerId) {
        return invested.getOrDefault(playerId, 0L);
    }

    HandOutcome playHand(TableEngine engine, int handNumber, long currentBb) {
        Map<String, Long> preHandStacks = SimulationAnalytics.snapshotStacks(engine);
        engine.startHand(rng.nextLong());

        List<PendingDecision> decisions = collector.isEnabled() ? new ArrayList<>() : null;
        HandRunner.playCurrentHand(engine, botMap, decisions, collector.tracker());

        List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                ? engine.getSnapshot().winnerIds()
                : List.of();
        tracker.recordWinners(winners);

        List<GameEvent> events = engine.drainEvents();
        tracker.consumeHandEvents(handNumber, currentBb, events, winners);
        collector.finishHand(
                handNumber, currentBb, preHandStacks, SimulationAnalytics.snapshotStacks(engine),
                events, winners, decisions
        );
        for (PokerBot bot : botMap.values()) {
            if (bot instanceof HandEventObserver observer) {
                observer.observeHandEvents(currentBb, events);
            }
        }
        return new HandOutcome(preHandStacks, events);
    }

    void recordChartPoint(String label, ToLongFunction<BotProfile> valueFn) {
        chartLabels.add(label);
        for (BotProfile p : profiles) {
            seriesData.get(p.id()).add(valueFn.applyAsLong(p));
        }
    }

    BotSimulationStats recordAndBuildStat(
            BotProfile profile,
            long finalChips,
            int totalHands,
            long bb,
            int tourneysPlayed,
            int tourneysWon,
            double sngWinPct,
            int itm,
            double itmPct,
            double avgPlace
    ) {
        long inv = investedOf(profile.id());
        long net = finalChips - inv;
        int hp = tracker.handsPlayed(profile.id());
        int hw = tracker.handsWon(profile.id());
        double handWinPct = hp == 0 ? 0.0 : (hw * 100.0) / hp;
        double bb100 = totalHands == 0 ? 0.0 : ((double) net / bb) * (100.0 / totalHands);
        double roi = inv == 0 ? 0.0 : (net * 100.0) / inv;

        long prevBr = startBankroll.get(profile.id());
        profile.recordSimulation(net, hp, hw, tourneysPlayed, tourneysWon, itm);

        return SimulationAnalytics.toBotStats(
                tracker.statsFor(profile.id(), profile.name()),
                profile, prevBr, profile.bankroll(), inv, finalChips, net,
                SimulationAnalytics.round2(bb100),
                SimulationAnalytics.round2(roi),
                SimulationAnalytics.round2(handWinPct),
                tourneysPlayed, tourneysWon, sngWinPct, itm, itmPct, avgPlace
        );
    }

    double showdownPercent(int totalHands) {
        return totalHands == 0 ? 0.0
                : SimulationAnalytics.round2((tracker.totalShowdowns() * 100.0) / totalHands);
    }

    int totalShowdowns() {
        return tracker.totalShowdowns();
    }

    SimulationSummary completeAndSaveDataset(
            DatasetRepository datasetRepository,
            String simId,
            String mode,
            long sb,
            long bb,
            long buyInOrStack,
            String blindSpeed,
            int totalHands,
            int totalTourneys,
            String chartYAxisLabel,
            List<BotSimulationStats> standings,
            List<String> highlights
    ) {
        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = totalHands / (elapsedMs / 1000.0);

        List<ChartSeries> chartSeries = profiles.stream()
                .map(p -> new ChartSeries(p.id(), p.name(), p.type(), seriesData.get(p.id())))
                .toList();

        datasetRepository.save(
                collector.buildSummary(simId, mode, sb, bb, totalHands, tracker.totalShowdowns(), profiles),
                collector.samples()
        );

        return new SimulationSummary(
                simId,
                mode,
                System.currentTimeMillis(),
                elapsedMs,
                SimulationAnalytics.round2(hps),
                totalHands,
                totalTourneys,
                tracker.totalShowdowns(),
                showdownPercent(totalHands),
                sb,
                bb,
                buyInOrStack,
                blindSpeed,
                masterSeed,
                standings,
                chartLabels,
                chartYAxisLabel,
                chartSeries,
                SimulationAnalytics.toCategoryStats(tracker),
                SimulationAnalytics.toBigPotEntries(tracker),
                SimulationAnalytics.collectNeuralReads(botMap, profiles),
                highlights
        );
    }
}