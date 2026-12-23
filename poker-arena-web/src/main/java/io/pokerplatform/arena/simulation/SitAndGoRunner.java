package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.model.SimulationSummary.BotSimulationStats;
import io.pokerplatform.arena.model.SimulationSummary.ChartSeries;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.simulation.DatasetCollector.PendingDecision;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.stats.TelemetryTracker;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.BlindStructure;
import io.pokerplatform.engine.tournament.Payout;
import io.pokerplatform.engine.tournament.PrizeStructure;
import io.pokerplatform.engine.view.TableSnapshot;
import io.pokerplatform.nn.NeuralPokerBot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Executes single-table and multi-tournament Sit & Go simulations with escalating blinds and payouts.
 */
final class SitAndGoRunner {
    private static final int MAX_CHART_POINTS = 60;
    private static final int SAFETY_MAX_HANDS_PER_SNG = 2000;

    private final BotRepository botRepository;
    private final BotFactory botFactory;
    private final DatasetRepository datasetRepository;

    SitAndGoRunner(
            BotRepository botRepository,
            BotFactory botFactory,
            DatasetRepository datasetRepository
    ) {
        this.botRepository = botRepository;
        this.botFactory = botFactory;
        this.datasetRepository = datasetRepository;
    }

    SimulationSummary run(
            String simId,
            SimulationRequest req,
            List<BotProfile> profiles,
            long masterSeed
    ) {
        int tourneyCount = Math.clamp(req.tournamentCount(), 1, 500);
        long buyIn = Math.max(10, req.buyIn());
        long startingChips = Math.max(100, req.startingStack());
        String speed = (req.blindSpeed() == null || req.blindSpeed().isBlank())
                ? "TURBO" : req.blindSpeed().toUpperCase();
        int handsPerLevel = Math.clamp(req.handsPerLevel(), 1, 100);

        for (BotProfile p : profiles) {
            if (p.bankroll() < buyIn) {
                throw new IllegalArgumentException(
                        "Bot \"" + p.name() + "\" has insufficient bankroll (" + p.bankroll()
                                + ") for the SNG buy-in (" + buyIn + ")."
                );
            }
        }

        BlindStructure blinds = BlindStructure.fromSpeed(speed);
        BlindLevel initialLevel = blinds.levelAt(0);
        long totalPrizePool = buyIn * profiles.size();
        List<Payout> payouts = PrizeStructure.calculate(profiles.size(), totalPrizePool);

        Random rng = new Random(masterSeed);
        Map<String, PokerBot> botMap = new LinkedHashMap<>();
        Map<String, Long> startBankroll = new HashMap<>();
        Map<String, Long> invested = new HashMap<>();
        Map<String, Long> prizesWon = new HashMap<>();
        Map<String, Integer> tourneyWinsByBot = new HashMap<>();
        Map<String, Integer> itmByBot = new HashMap<>();
        Map<String, Long> placeSumByBot = new HashMap<>();
        TelemetryTracker tracker = new TelemetryTracker();

        for (BotProfile p : profiles) {
            tracker.registerPlayer(p.id(), p.name());
            botMap.put(p.id(), botFactory.create(p, rng.nextLong()));
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), 0L);
            prizesWon.put(p.id(), 0L);
            tourneyWinsByBot.put(p.id(), 0);
            itmByBot.put(p.id(), 0);
            placeSumByBot.put(p.id(), 0L);
        }

        boolean singleSngMode = (tourneyCount == 1);
        List<String> chartLabels = new ArrayList<>();
        Map<String, List<Long>> seriesData = new LinkedHashMap<>();
        chartLabels.add(singleSngMode ? "Start" : "0");
        for (BotProfile p : profiles) {
            seriesData.put(p.id(), new ArrayList<>(List.of(singleSngMode ? startingChips : 0L)));
        }

        int sampleStep = Math.max(1, tourneyCount / MAX_CHART_POINTS);
        int totalHandsPlayed = 0;
        DatasetCollector collector = new DatasetCollector(profiles);
        List<String> highlights = new ArrayList<>();
        long startNs = System.nanoTime();

        for (int t = 1; t <= tourneyCount; t++) {
            TableConfig cfg = TableConfig.tournament(
                    "sng-" + t,
                    profiles.size(),
                    initialLevel.smallBlind(),
                    initialLevel.bigBlind(),
                    initialLevel.ante(),
                    startingChips
            );
            TableEngine engine = new TableEngine(cfg);

            for (int i = 0; i < profiles.size(); i++) {
                BotProfile p = profiles.get((i + t - 1) % profiles.size());
                engine.seatPlayer(i, p.id(), p.name(), startingChips, true);
                invested.merge(p.id(), buyIn, Long::sum);
            }
            engine.drainEvents();

            List<String> eliminationOrder = new ArrayList<>(profiles.size());
            int sngHands = 0;
            long currentBb = initialLevel.bigBlind();

            while (engine.canStartHand() && sngHands < SAFETY_MAX_HANDS_PER_SNG) {
                if (sngHands > 0 && sngHands % handsPerLevel == 0) {
                    BlindLevel lvl = blinds.levelAt(sngHands / handsPerLevel);
                    currentBb = lvl.bigBlind();
                    engine.updateBlinds(lvl.smallBlind(), lvl.bigBlind(), lvl.ante());
                }

                Map<String, Long> preHandStacks = SimulationAnalytics.snapshotStacks(engine);
                engine.startHand(rng.nextLong());
                sngHands++;
                totalHandsPlayed++;

                List<PendingDecision> decisions = collector.isEnabled() ? new ArrayList<>() : null;
                HandRunner.playCurrentHand(engine, botMap, decisions, collector.tracker());

                List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                        ? engine.getSnapshot().winnerIds()
                        : List.of();
                tracker.recordWinners(winners);

                List<GameEvent> events = engine.drainEvents();
                tracker.consumeHandEvents(totalHandsPlayed, currentBb, events, winners);
                collector.finishHand(
                        totalHandsPlayed, currentBb, preHandStacks, SimulationAnalytics.snapshotStacks(engine),
                        events, winners, decisions
                );
                for (PokerBot b : botMap.values()) {
                    if (b instanceof NeuralPokerBot nb) {
                        nb.observeHandEvents(currentBb, events);
                    }
                }

                recordEliminations(events, preHandStacks, eliminationOrder);

                if (singleSngMode && (sngHands <= 50 || sngHands % 3 == 0 || !engine.canStartHand())) {
                    chartLabels.add("#" + sngHands);
                    Map<String, Long> stacksNow = SimulationAnalytics.snapshotStacks(engine);
                    for (BotProfile p : profiles) {
                        seriesData.get(p.id()).add(stacksNow.getOrDefault(p.id(), 0L));
                    }
                }
            }

            engine.getSnapshot().seats().stream()
                    .filter(s -> !eliminationOrder.contains(s.playerId()))
                    .sorted(Comparator.comparingLong(TableSnapshot.FullSeatSnapshot::stack))
                    .forEach(s -> eliminationOrder.add(s.playerId()));

            distributePrizes(
                    eliminationOrder, payouts, prizesWon, placeSumByBot,
                    tourneyWinsByBot, itmByBot, singleSngMode, highlights
            );

            if (!singleSngMode && (t % sampleStep == 0 || t == tourneyCount)) {
                chartLabels.add("T" + t);
                for (BotProfile p : profiles) {
                    long net = prizesWon.get(p.id()) - invested.get(p.id());
                    seriesData.get(p.id()).add(net);
                }
            }
        }

        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = totalHandsPlayed / (elapsedMs / 1000.0);

        List<BotSimulationStats> standings = buildStandings(
                profiles, tracker, startBankroll, invested, prizesWon,
                tourneyWinsByBot, itmByBot, placeSumByBot,
                tourneyCount, totalHandsPlayed, initialLevel.bigBlind()
        );

        if (singleSngMode) {
            highlights.sort(Comparator.naturalOrder());
            standings.sort(Comparator.comparingDouble(BotSimulationStats::avgFinishPlace));
        } else {
            standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());
            BotSimulationStats top = standings.getFirst();
            highlights.add("Series Champion: " + top.botName() + " (" + top.tournamentsWon() + "/" + tourneyCount
                    + " wins, ROI: " + top.roiPercent() + "%)");
            highlights.add("Tournaments: " + tourneyCount + ", Buy-in: " + buyIn + ", Prize Pool/SNG: " + totalPrizePool);
            highlights.add("Blind Speed: " + speed + " (every " + handsPerLevel + " hands)");
        }

        double sdPct = totalHandsPlayed == 0 ? 0.0
                : SimulationAnalytics.round2((tracker.totalShowdowns() * 100.0) / totalHandsPlayed);

        List<ChartSeries> chartSeries = profiles.stream()
                .map(p -> new ChartSeries(p.id(), p.name(), p.type(), seriesData.get(p.id())))
                .toList();

        datasetRepository.save(
                collector.buildSummary(simId, "SNG", initialLevel.smallBlind(), initialLevel.bigBlind(),
                        totalHandsPlayed, tracker.totalShowdowns(), profiles),
                collector.samples()
        );

        return new SimulationSummary(
                simId,
                "SNG",
                System.currentTimeMillis(),
                elapsedMs,
                SimulationAnalytics.round2(hps),
                totalHandsPlayed,
                tourneyCount,
                tracker.totalShowdowns(),
                sdPct,
                initialLevel.smallBlind(),
                initialLevel.bigBlind(),
                buyIn,
                speed,
                masterSeed,
                standings,
                chartLabels,
                singleSngMode ? "Tournament Stack (Chips)" : "Cumulative Profit (Chips)",
                chartSeries,
                SimulationAnalytics.toCategoryStats(tracker),
                SimulationAnalytics.toBigPotEntries(tracker),
                SimulationAnalytics.collectNeuralReads(botMap, profiles),
                highlights
        );
    }

    private static void recordEliminations(
            List<GameEvent> events,
            Map<String, Long> preHandStacks,
            List<String> eliminationOrder
    ) {
        List<String> bustedThisHand = new ArrayList<>();
        for (GameEvent ev : events) {
            if (ev instanceof GameEvent.PlayerEliminated pe) {
                bustedThisHand.add(pe.playerId());
            }
        }
        bustedThisHand.sort(Comparator.comparingLong(id -> preHandStacks.getOrDefault(id, 0L)));
        for (String bustedId : bustedThisHand) {
            if (!eliminationOrder.contains(bustedId)) {
                eliminationOrder.add(bustedId);
            }
        }
    }

    private void distributePrizes(
            List<String> eliminationOrder,
            List<Payout> payouts,
            Map<String, Long> prizesWon,
            Map<String, Long> placeSumByBot,
            Map<String, Integer> tourneyWinsByBot,
            Map<String, Integer> itmByBot,
            boolean singleSngMode,
            List<String> highlights
    ) {
        int n = eliminationOrder.size();
        for (int idx = 0; idx < n; idx++) {
            String pid = eliminationOrder.get(idx);
            int place = n - idx;
            long prize = (place <= payouts.size()) ? payouts.get(place - 1).chips() : 0L;

            prizesWon.merge(pid, prize, Long::sum);
            placeSumByBot.merge(pid, (long) place, Long::sum);
            if (place == 1) {
                tourneyWinsByBot.merge(pid, 1, Integer::sum);
            }
            if (prize > 0) {
                itmByBot.merge(pid, 1, Integer::sum);
            }

            if (singleSngMode) {
                BotProfile bp = botRepository.findById(pid);
                String bName = bp != null ? bp.name() : pid;
                String prizeText = prize > 0 ? (" — prize +" + prize + " chips") : "";
                highlights.add("#" + place + ": " + bName + prizeText);
            }
        }
    }

    private static List<BotSimulationStats> buildStandings(
            List<BotProfile> profiles,
            TelemetryTracker tracker,
            Map<String, Long> startBankroll,
            Map<String, Long> invested,
            Map<String, Long> prizesWon,
            Map<String, Integer> tourneyWinsByBot,
            Map<String, Integer> itmByBot,
            Map<String, Long> placeSumByBot,
            int tourneyCount,
            int totalHandsPlayed,
            long initialBb
    ) {
        List<BotSimulationStats> standings = new ArrayList<>(profiles.size());
        for (BotProfile p : profiles) {
            long inv = invested.get(p.id());
            long wonChips = prizesWon.get(p.id());
            long net = wonChips - inv;
            int hp = tracker.handsPlayed(p.id());
            int hw = tracker.handsWon(p.id());
            int tw = tourneyWinsByBot.get(p.id());
            int itm = itmByBot.get(p.id());
            double handWinPct = hp == 0 ? 0.0 : (hw * 100.0) / hp;
            double sngWinPct = (tw * 100.0) / tourneyCount;
            double itmPct = (itm * 100.0) / tourneyCount;
            double avgPlace = (double) placeSumByBot.get(p.id()) / tourneyCount;
            double roi = inv == 0 ? 0.0 : (net * 100.0) / inv;
            double bb100 = totalHandsPlayed == 0 ? 0.0
                    : ((double) net / initialBb) * (100.0 / totalHandsPlayed);

            long prevBr = startBankroll.get(p.id());
            p.recordSimulation(net, hp, hw, tourneyCount, tw, itm);

            standings.add(SimulationAnalytics.toBotStats(
                    tracker.statsFor(p.id(), p.name()), p, prevBr, p.bankroll(), inv, wonChips, net,
                    SimulationAnalytics.round2(bb100),
                    SimulationAnalytics.round2(roi),
                    SimulationAnalytics.round2(handWinPct),
                    tourneyCount, tw,
                    SimulationAnalytics.round2(sngWinPct),
                    itm,
                    SimulationAnalytics.round2(itmPct),
                    SimulationAnalytics.round2(avgPlace)
            ));
        }
        return standings;
    }
}