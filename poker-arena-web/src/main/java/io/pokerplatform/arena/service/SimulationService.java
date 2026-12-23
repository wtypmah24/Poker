package io.pokerplatform.arena.service;

import io.pokerplatform.arena.bot.ConfigurableBot;
import io.pokerplatform.arena.model.ArenaModels.*;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.*;
import io.pokerplatform.engine.stats.HudStats;
import io.pokerplatform.engine.stats.TelemetryTracker;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.BlindStructure;
import io.pokerplatform.engine.tournament.Payout;
import io.pokerplatform.engine.tournament.PrizeStructure;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.TableSnapshot;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.FeatureExtractor;
import io.pokerplatform.nn.NeuralPokerBot;
import io.pokerplatform.nn.OpponentTracker;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.DatasetSummary;

import java.util.*;

/**
 * Запускает симуляции Cash Game и Sit & Go турниров напрямую через TableEngine,
 * собирает расширенный префлоп и постфлоп HUD (VPIP, PFR, 3-Bet, AF, WTSD, W$SD, WWSF, C-Bet, AFq по улицам).
 */
public final class SimulationService {
    private static final int MAX_CHART_POINTS = 60;
    private static final int MAX_DATASET_SAMPLES = 25_000;

    private final ArenaStore store;

    public SimulationService(ArenaStore store) {
        this.store = store;
    }

    public SimulationSummary run(SimulationRequest req) {
        if (req.botIds() == null || req.botIds().size() < 2 || req.botIds().size() > 10) {
            throw new IllegalArgumentException("Для арены выберите от 2 до 10 ботов");
        }

        List<BotProfile> profiles = new ArrayList<>(req.botIds().size());
        for (String botId : req.botIds()) {
            BotProfile p = store.getBot(botId);
            if (p == null) {
                throw new IllegalArgumentException("Бот не найден: " + botId);
            }
            profiles.add(p);
        }

        long seed = req.seed() == 0 ? System.currentTimeMillis() : req.seed();
        String mode = req.mode() == null ? "CASH" : req.mode().trim().toUpperCase();

        SimulationSummary summary = switch (mode) {
            case "SNG", "SIT_AND_GO" -> runSitAndGo(req, profiles, seed);
            case "CASH" -> runCashGame(req, profiles, seed);
            default -> throw new IllegalArgumentException("Неизвестный режим арены: " + mode);
        };

        store.saveSimulation(summary);
        return summary;
    }

    private PokerBot instantiateBot(BotProfile p, long seed) {
        if ("NEURAL".equalsIgnoreCase(p.type())) {
            ActorCriticNetwork net = store.getNeuralNetwork(p.id());
            if (net != null) {
                float temp = net.inputDim >= 46 ? 0.55f : 0.25f;
                return new NeuralPokerBot(p.id(), p.name(), net, temp, seed);
            }
            return BotRegistry.create("NEURAL", p.id(), p.name(), seed);
        }
        return ConfigurableBot.instantiate(
                p.id(), p.name(), p.type(),
                p.tightness(), p.aggression(), p.bluffFrequency(),
                seed
        );
    }

    private SimulationSummary runCashGame(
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

        for (BotProfile p : profiles) {
            long minNeeded = useBotBankroll ? bb * 2 : defaultStack;
            if (p.bankroll() < minNeeded) {
                throw new IllegalArgumentException(
                        "У бота \"" + p.name() + "\" недостаточно банкролла (" + p.bankroll() + "). Минимум: " + minNeeded + ". Пополните банкролл."
                );
            }
        }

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
            botMap.put(p.id(), instantiateBot(p, rng.nextLong()));
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), seatStack);
            engine.seatPlayer(i, p.id(), p.name(), seatStack, true);
        }
        engine.drainEvents();

        List<String> chartLabels = new ArrayList<>();
        Map<String, List<Long>> seriesData = new LinkedHashMap<>();
        for (BotProfile p : profiles) {
            seriesData.put(p.id(), new ArrayList<>());
            seriesData.get(p.id()).add(0L);
        }
        chartLabels.add("0");

        int sampleStep = Math.max(1, handCount / MAX_CHART_POINTS);
        int actualHands = 0;
        String simId = store.nextSimulationId();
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

            Map<String, Long> preHandStacks = currentStacks(engine);
            engine.startHand(rng.nextLong());
            actualHands++;

            List<PendingDecision> decisions = collector.enabled() ? new ArrayList<>() : null;
            playCurrentHand(engine, botMap, decisions, collector.tracker);

            List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                    ? engine.getSnapshot().winnerIds()
                    : List.of();
            tracker.recordWinners(winners);

            List<GameEvent> handEvents = engine.drainEvents();
            tracker.consumeHandEvents(actualHands, bb, handEvents, winners);
            collector.finishHand(actualHands, bb, preHandStacks, currentStacks(engine), handEvents, winners, decisions);
            for (PokerBot b : botMap.values()) {
                if (b instanceof NeuralPokerBot nb) {
                    nb.observeHandEvents(bb, handEvents);
                }
            }

            if (h % sampleStep == 0 || h == handCount || !engine.canStartHand()) {
                chartLabels.add("#" + h);
                Map<String, Long> stacksNow = currentStacks(engine);
                for (BotProfile p : profiles) {
                    long net = stacksNow.getOrDefault(p.id(), 0L) - invested.get(p.id());
                    seriesData.get(p.id()).add(net);
                }
            }
        }

        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = actualHands / (elapsedMs / 1000.0);

        Map<String, Long> finalStacks = currentStacks(engine);
        List<BotSimulationStats> standings = new ArrayList<>(profiles.size());
        final int totalHands = actualHands;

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

            standings.add(toBotSimulationStats(
                    tracker.statsFor(p.id(), p.name()), p, prevBr, p.bankroll(), inv, fin, net,
                    round2(bb100), round2(roi), round2(winPct),
                    0, 0, 0.0, 0, 0.0, 0.0
            ));
        }

        standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());

        List<ChartSeries> chartSeries = profiles.stream()
                .map(p -> new ChartSeries(p.id(), p.name(), p.type(), seriesData.get(p.id())))
                .toList();

        List<String> highlights = new ArrayList<>();
        if (!standings.isEmpty()) {
            BotSimulationStats top = standings.getFirst();
            highlights.add("Chip Leader: " + top.botName() + " (" + formatSigned(top.netChips()) + ", " + top.bbPer100() + " BB/100)");
            BotSimulationStats mostWins = standings.stream()
                    .max(Comparator.comparingInt(BotSimulationStats::handsWon))
                    .orElse(top);
            highlights.add("Most Hands Won: " + mostWins.botName() + " (" + mostWins.handsWon() + " hands, " + mostWins.handWinPercent() + "%)");
        }
        double sdPct = actualHands == 0 ? 0.0 : round2((tracker.totalShowdowns() * 100.0) / actualHands);
        highlights.add("Hands Played: " + actualHands + " | Reached Showdown: " + tracker.totalShowdowns() + " (" + sdPct + "%)");

        store.saveDataset(
                collector.buildSummary(simId, "CASH", sb, bb, actualHands, tracker.totalShowdowns(), profiles),
                collector.samples
        );

        return new SimulationSummary(
                simId,
                "CASH",
                System.currentTimeMillis(),
                elapsedMs,
                round2(hps),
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
                toCategoryStats(tracker),
                toBigPotEntries(tracker),
                collectNeuralReads(botMap, profiles),
                highlights
        );
    }

    private SimulationSummary runSitAndGo(SimulationRequest req, List<BotProfile> profiles, long masterSeed) {
        int tourneyCount = Math.clamp(req.tournamentCount(), 1, 500);
        long buyIn = Math.max(10, req.buyIn());
        long startingChips = Math.max(100, req.startingStack());
        String speed = (req.blindSpeed() == null || req.blindSpeed().isBlank()) ? "TURBO" : req.blindSpeed().toUpperCase();
        int handsPerLevel = Math.clamp(req.handsPerLevel(), 1, 100);

        for (BotProfile p : profiles) {
            if (p.bankroll() < buyIn) {
                throw new IllegalArgumentException(
                        "У бота \"" + p.name() + "\" недостаточно банкролла (" + p.bankroll() + ") для бай-ина SNG (" + buyIn + ")."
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
        }

        for (BotProfile p : profiles) {
            botMap.put(p.id(), instantiateBot(p, rng.nextLong()));
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), 0L);
            prizesWon.put(p.id(), 0L);
            tourneyWinsByBot.put(p.id(), 0);
            itmByBot.put(p.id(), 0);
            placeSumByBot.put(p.id(), 0L);
        }

        List<String> chartLabels = new ArrayList<>();
        Map<String, List<Long>> seriesData = new LinkedHashMap<>();
        for (BotProfile p : profiles) {
            seriesData.put(p.id(), new ArrayList<>());
        }

        boolean singleSngMode = (tourneyCount == 1);
        if (singleSngMode) {
            chartLabels.add("Start");
            for (BotProfile p : profiles) {
                seriesData.get(p.id()).add(startingChips);
            }
        } else {
            chartLabels.add("0");
            for (BotProfile p : profiles) {
                seriesData.get(p.id()).add(0L);
            }
        }

        int sampleStep = Math.max(1, tourneyCount / MAX_CHART_POINTS);
        int totalHandsPlayed = 0;
        String simId = store.nextSimulationId();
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
            int safetyMaxHands = 2000;
            long currentBb = initialLevel.bigBlind();

            while (engine.canStartHand() && sngHands < safetyMaxHands) {
                if (sngHands > 0 && sngHands % handsPerLevel == 0) {
                    BlindLevel lvl = blinds.levelAt(sngHands / handsPerLevel);
                    currentBb = lvl.bigBlind();
                    engine.updateBlinds(lvl.smallBlind(), lvl.bigBlind(), lvl.ante());
                }

                Map<String, Long> preHandStacks = currentStacks(engine);
                engine.startHand(rng.nextLong());
                sngHands++;
                totalHandsPlayed++;

                List<PendingDecision> decisions = collector.enabled() ? new ArrayList<>() : null;
                playCurrentHand(engine, botMap, decisions, collector.tracker);

                List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                        ? engine.getSnapshot().winnerIds()
                        : List.of();
                tracker.recordWinners(winners);

                List<GameEvent> events = engine.drainEvents();
                tracker.consumeHandEvents(totalHandsPlayed, currentBb, events, winners);
                collector.finishHand(totalHandsPlayed, currentBb, preHandStacks, currentStacks(engine), events, winners, decisions);

                for (PokerBot b : botMap.values()) {
                    if (b instanceof NeuralPokerBot nb) {
                        nb.observeHandEvents(currentBb, events);
                    }
                }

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

                if (singleSngMode && (sngHands <= 50 || sngHands % 3 == 0 || !engine.canStartHand())) {
                    chartLabels.add("#" + sngHands);
                    Map<String, Long> stacksNow = currentStacks(engine);
                    for (BotProfile p : profiles) {
                        seriesData.get(p.id()).add(stacksNow.getOrDefault(p.id(), 0L));
                    }
                }
            }

            engine.getSnapshot().seats().stream()
                    .filter(s -> !eliminationOrder.contains(s.playerId()))
                    .sorted(Comparator.comparingLong(TableSnapshot.FullSeatSnapshot::stack))
                    .forEach(s -> eliminationOrder.add(s.playerId()));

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
                    BotProfile bp = store.getBot(pid);
                    String bName = bp != null ? bp.name() : pid;
                    String prizeText = prize > 0 ? (" — prize +" + prize + " chips") : "";
                    highlights.add("#" + place + ": " + bName + prizeText);
                }
            }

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
                    : ((double) net / initialLevel.bigBlind()) * (100.0 / totalHandsPlayed);

            long prevBr = startBankroll.get(p.id());
            p.recordSimulation(net, hp, hw, tourneyCount, tw, itm);

            standings.add(toBotSimulationStats(
                    tracker.statsFor(p.id(), p.name()), p, prevBr, p.bankroll(), inv, wonChips, net,
                    round2(bb100), round2(roi), round2(handWinPct),
                    tourneyCount, tw, round2(sngWinPct), itm, round2(itmPct), round2(avgPlace)
            ));
        }

        if (singleSngMode) {
            highlights.sort(Comparator.naturalOrder());
            standings.sort(Comparator.comparingDouble(BotSimulationStats::avgFinishPlace));
        } else {
            standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());
            BotSimulationStats top = standings.getFirst();
            highlights.add("Series Champion: " + top.botName() + " (" + top.tournamentsWon() + "/" + tourneyCount + " wins, ROI: " + top.roiPercent() + "%)");
            highlights.add("Tournaments: " + tourneyCount + ", Buy-in: " + buyIn + ", Prize Pool/SNG: " + totalPrizePool);
            highlights.add("Blind Speed: " + speed + " (every " + handsPerLevel + " hands)");
        }

        double sdPct = totalHandsPlayed == 0 ? 0.0 : round2((tracker.totalShowdowns() * 100.0) / totalHandsPlayed);

        List<ChartSeries> chartSeries = profiles.stream()
                .map(p -> new ChartSeries(p.id(), p.name(), p.type(), seriesData.get(p.id())))
                .toList();

        store.saveDataset(
                collector.buildSummary(simId, "SNG", initialLevel.smallBlind(), initialLevel.bigBlind(),
                        totalHandsPlayed, tracker.totalShowdowns(), profiles),
                collector.samples
        );

        return new SimulationSummary(
                simId,
                "SNG",
                System.currentTimeMillis(),
                elapsedMs,
                round2(hps),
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
                toCategoryStats(tracker),
                toBigPotEntries(tracker),
                collectNeuralReads(botMap, profiles),
                highlights
        );
    }

    private static BotSimulationStats toBotSimulationStats(
            HudStats hud,
            BotProfile p,
            long prevBr,
            long newBr,
            long inv,
            long fin,
            long net,
            double bb100,
            double roi,
            double winPct,
            int tourneysPlayed,
            int tourneysWon,
            double sngWinPct,
            int itm,
            double itmPct,
            double avgPlace
    ) {
        return new BotSimulationStats(
                hud.playerId(), p.name(), p.type(),
                prevBr, newBr, inv, fin, net,
                bb100, roi,
                hud.handsPlayed(), hud.handsWon(), winPct,
                hud.vpipPercent(), hud.pfrPercent(), hud.threeBetPercent(), hud.aggressionFactor(),
                hud.wtsdPercent(), hud.wsdPercent(), hud.wwsfPercent(),
                hud.cbetFlopPercent(), hud.foldToCbetFlopPercent(),
                hud.flopAfqPercent(), hud.turnAfqPercent(), hud.riverAfqPercent(), hud.foldToRiverBetPercent(),
                hud.allInCount(), hud.bestHandDescription(),
                tourneysPlayed, tourneysWon, sngWinPct, itm, itmPct, avgPlace,
                hud.biggestPotWon()
        );
    }

    private static List<CategoryStat> toCategoryStats(TelemetryTracker tracker) {
        return tracker.buildCategoryStats().stream()
                .map(c -> new CategoryStat(c.category(), c.count(), c.percent()))
                .toList();
    }

    private static List<BigPotEntry> toBigPotEntries(TelemetryTracker tracker) {
        return tracker.buildTopPots().stream()
                .map(e -> new BigPotEntry(
                        e.handNumber(),
                        e.winnerName(),
                        e.potAmount(),
                        e.handDescription())
                )
                .toList();
    }

    private record PendingDecision(
            String playerId,
            float[] features,
            boolean[] mask,
            int actionBucket,
            String phase
    ) {
    }

    private static final class DatasetCollector {
        final Map<String, BotProfile> profileMap = new HashMap<>();
        final OpponentTracker tracker = new OpponentTracker();
        final List<DatasetSample> samples = new ArrayList<>();
        final Map<String, Integer> phaseCounts = new LinkedHashMap<>();
        final Map<String, Integer> actionCounts = new LinkedHashMap<>();

        DatasetCollector(List<BotProfile> profiles) {
            for (BotProfile p : profiles) {
                profileMap.put(p.id(), p);
            }
        }

        boolean enabled() {
            return samples.size() < MAX_DATASET_SAMPLES;
        }

        void finishHand(
                int handNumber,
                long bigBlind,
                Map<String, Long> preStacks,
                Map<String, Long> postStacks,
                List<GameEvent> events,
                List<String> winners,
                List<PendingDecision> decisions
        ) {
            tracker.observeHandEvents(bigBlind, events);
            if (decisions == null || decisions.isEmpty() || !enabled()) {
                return;
            }
            long safeBb = Math.max(1L, bigBlind);
            boolean reachedShowdown = false;
            long totalPot = 0L;
            for (GameEvent ev : events) {
                if (ev instanceof GameEvent.HandCompleted hc) {
                    reachedShowdown = hc.reachedShowdown();
                    totalPot = hc.totalPot();
                }
            }
            double potBb = round2((double) totalPot / safeBb);
            Set<String> winnerSet = winners != null ? new HashSet<>(winners) : Set.of();

            for (PendingDecision d : decisions) {
                if (samples.size() >= MAX_DATASET_SAMPLES) break;
                BotProfile bp = profileMap.get(d.playerId());
                long delta = postStacks.getOrDefault(d.playerId(), 0L) - preStacks.getOrDefault(d.playerId(), 0L);
                float reward = Math.clamp((float) ((double) delta / (10.0 * safeBb)), -5.0f, 5.0f);
                String pName = bp != null ? bp.name() : d.playerId();
                String pStyle = bp != null ? bp.type() : "UNKNOWN";
                samples.add(new DatasetSample(
                        d.features(),
                        d.mask(),
                        d.actionBucket(),
                        reward,
                        d.playerId(),
                        pName,
                        pStyle,
                        d.phase(),
                        handNumber,
                        potBb,
                        reachedShowdown,
                        winnerSet.contains(d.playerId())
                ));
                phaseCounts.merge(d.phase(), 1, Integer::sum);
                actionCounts.merge(String.valueOf(d.actionBucket()), 1, Integer::sum);
            }
        }

        DatasetSummary buildSummary(
                String simId,
                String mode,
                long sb,
                long bb,
                int handsCount,
                int showdownCount,
                List<BotProfile> profiles
        ) {
            List<String> botNames = profiles.stream().map(BotProfile::name).toList();
            String label = simId + " · " + mode + " · " + handsCount + "h · " + sb + "/" + bb + " · " + String.join(", ", botNames);
            return new DatasetSummary(
                    simId,
                    label,
                    mode,
                    System.currentTimeMillis(),
                    sb,
                    bb,
                    handsCount,
                    samples.size(),
                    showdownCount,
                    botNames,
                    Map.copyOf(phaseCounts),
                    Map.copyOf(actionCounts)
            );
        }
    }

    private static void playCurrentHand(
            TableEngine engine,
            Map<String, PokerBot> botMap,
            List<PendingDecision> decisions,
            OpponentTracker tracker
    ) {
        int guard = 0;
        Set<String> preflopRaisers = new HashSet<>();
        while (engine.phase().isBettingPhase() && guard++ < 500) {
            String activeId = engine.activePlayerId();
            if (activeId == null) break;
            PokerBot bot = botMap.get(activeId);
            PlayerView view = engine.getPlayerView(activeId);

            float[] feats = null;
            boolean[] mask = null;
            if (decisions != null && decisions.size() < MAX_DATASET_SAMPLES) {
                OpponentTracker.OpponentSummary oppSummary = tracker.snapshotFor(view, activeId);
                feats = FeatureExtractor.extract(view, preflopRaisers.contains(activeId), 0, oppSummary);
                mask = FeatureExtractor.legalActionMask(view, false);
            }

            PlayerAction applied;
            try {
                applied = bot.decide(view);
                engine.applyAction(applied);
            } catch (GameException ex) {
                LegalActions legal = view.legalActions();
                if (legal.canCheck()) applied = PlayerAction.check(activeId);
                else if (legal.canCall()) applied = PlayerAction.call(activeId);
                else applied = PlayerAction.fold(activeId);
                engine.applyAction(applied);
            }

            if (decisions != null && feats != null) {
                int bucket = FeatureExtractor.mapActionToBucket(applied, view);
                decisions.add(new PendingDecision(activeId, feats, mask, bucket, view.phase().name()));
            }
            if (view.phase() == GamePhase.PRE_FLOP && (applied.type() == ActionType.BET
                    || applied.type() == ActionType.RAISE || applied.type() == ActionType.ALL_IN)) {
                preflopRaisers.add(activeId);
            }
        }
    }

    private static Map<String, Long> currentStacks(TableEngine engine) {
        Map<String, Long> map = new HashMap<>();
        for (var seat : engine.getSnapshot().seats()) {
            map.put(seat.playerId(), seat.stack());
        }
        return map;
    }

    private static double round2(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.round(v * 100.0) / 100.0;
    }

    private static String formatSigned(long v) {
        return v >= 0 ? "+" + v : String.valueOf(v);
    }

    private static List<OpponentReadView> collectNeuralReads(
            Map<String, PokerBot> botMap,
            List<BotProfile> profiles
    ) {
        Map<String, String> nameById = new HashMap<>();
        for (BotProfile p : profiles) nameById.put(p.id(), p.name());

        List<OpponentReadView> reads = new ArrayList<>();
        for (PokerBot bot : botMap.values()) {
            if (bot instanceof NeuralPokerBot nb && nb.tracksOpponents()) {
                for (OpponentTracker.OpponentRead r : nb.getOpponentReads()) {
                    reads.add(new OpponentReadView(
                            nb.name(),
                            nameById.getOrDefault(r.playerId(), r.playerId()),
                            r.archetype(),
                            r.handsObserved(),
                            r.vpipPercent(),
                            r.pfrPercent(),
                            r.flopFoldPercent(),
                            r.trAggroPercent(),
                            r.wtsdPercent()
                    ));
                }
            }
        }
        return reads;
    }
}