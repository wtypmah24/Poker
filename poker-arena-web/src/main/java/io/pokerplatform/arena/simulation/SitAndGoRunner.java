package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.model.SimulationSummary.BotSimulationStats;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.simulation.SimulationSession.HandOutcome;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.BlindStructure;
import io.pokerplatform.engine.tournament.Payout;
import io.pokerplatform.engine.tournament.PrizeStructure;
import io.pokerplatform.engine.view.TableSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

        SimulationSession.validateBankrolls(profiles, buyIn, "the SNG buy-in");

        BlindStructure blinds = BlindStructure.fromSpeed(speed);
        BlindLevel initialLevel = blinds.levelAt(0);
        long totalPrizePool = buyIn * profiles.size();
        List<Payout> payouts = PrizeStructure.calculate(profiles.size(), totalPrizePool);

        boolean singleSngMode = (tourneyCount == 1);
        SimulationSession session = new SimulationSession(
                profiles, botFactory, masterSeed,
                singleSngMode ? "Start" : "0",
                singleSngMode ? startingChips : 0L
        );

        Map<String, Long> prizesWon = new HashMap<>();
        Map<String, Integer> tourneyWinsByBot = new HashMap<>();
        Map<String, Integer> itmByBot = new HashMap<>();
        Map<String, Long> placeSumByBot = new HashMap<>();
        for (BotProfile p : profiles) {
            prizesWon.put(p.id(), 0L);
            tourneyWinsByBot.put(p.id(), 0);
            itmByBot.put(p.id(), 0);
            placeSumByBot.put(p.id(), 0L);
        }

        int sampleStep = Math.max(1, tourneyCount / MAX_CHART_POINTS);
        int totalHandsPlayed = 0;
        List<String> highlights = new ArrayList<>();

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
                session.addInvested(p.id(), buyIn);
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

                sngHands++;
                totalHandsPlayed++;
                HandOutcome outcome = session.playHand(engine, totalHandsPlayed, currentBb);
                recordEliminations(outcome.events(), outcome.preHandStacks(), eliminationOrder);

                if (singleSngMode && (sngHands <= 50 || sngHands % 3 == 0 || !engine.canStartHand())) {
                    Map<String, Long> stacksNow = SimulationAnalytics.snapshotStacks(engine);
                    session.recordChartPoint("#" + sngHands, p -> stacksNow.getOrDefault(p.id(), 0L));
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
                session.recordChartPoint("T" + t, p -> prizesWon.get(p.id()) - session.investedOf(p.id()));
            }
        }

        List<BotSimulationStats> standings = new ArrayList<>(profiles.size());
        for (BotProfile p : profiles) {
            int tw = tourneyWinsByBot.get(p.id());
            int itm = itmByBot.get(p.id());
            double sngWinPct = SimulationAnalytics.round2((tw * 100.0) / tourneyCount);
            double itmPct = SimulationAnalytics.round2((itm * 100.0) / tourneyCount);
            double avgPlace = SimulationAnalytics.round2((double) placeSumByBot.get(p.id()) / tourneyCount);

            standings.add(session.recordAndBuildStat(
                    p, prizesWon.get(p.id()), totalHandsPlayed, initialLevel.bigBlind(),
                    tourneyCount, tw, sngWinPct, itm, itmPct, avgPlace
            ));
        }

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

        return session.completeAndSaveDataset(
                datasetRepository, simId, "SNG",
                initialLevel.smallBlind(), initialLevel.bigBlind(), buyIn, speed,
                totalHandsPlayed, tourneyCount,
                singleSngMode ? "Tournament Stack (Chips)" : "Cumulative Profit (Chips)",
                standings, highlights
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
}