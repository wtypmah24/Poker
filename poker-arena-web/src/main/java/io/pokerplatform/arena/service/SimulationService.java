package io.pokerplatform.arena.service;

import io.pokerplatform.arena.bot.ConfigurableBot;
import io.pokerplatform.arena.model.ArenaModels;
import io.pokerplatform.arena.model.ArenaModels.*;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.*;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.BlindStructure;
import io.pokerplatform.engine.tournament.Payout;
import io.pokerplatform.engine.tournament.PrizeStructure;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralPokerBot;
import io.pokerplatform.nn.OpponentTracker;

import java.util.*;

/**
 * Запускает симуляции Cash Game и Sit & Go турниров напрямую через TableEngine,
 * собирает расширенный префлоп и постфлоп HUD (VPIP, PFR, 3-Bet, AF, WTSD, W$SD, WWSF, C-Bet, AFq по улицам).
 */
public final class SimulationService {
    private static final int MAX_CHART_POINTS = 60;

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

    private SimulationSummary runCashGame(SimulationRequest req, List<BotProfile> profiles, long masterSeed) {
        long sb = Math.max(1, req.smallBlind());
        long bb = Math.max(sb, req.bigBlind());
        long defaultStack = Math.max(bb * 2, req.startingStack());
        int handCount = Math.max(1, Math.min(20000, req.handCount()));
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
        TelemetryTracker tracker = new TelemetryTracker(profiles);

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

            engine.startHand(rng.nextLong());
            actualHands++;

            playCurrentHand(engine, botMap);

            List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                    ? engine.getSnapshot().winnerIds()
                    : List.of();
            for (String winnerId : winners) {
                tracker.handsWon.merge(winnerId, 1, Integer::sum);
            }

            List<GameEvent> handEvents = engine.drainEvents();
            tracker.consumeHandEvents(actualHands, bb, handEvents, winners);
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
            int hp = tracker.handsPlayed.get(p.id());
            int hw = tracker.handsWon.get(p.id());
            double winPct = hp == 0 ? 0.0 : (hw * 100.0) / hp;
            double bb100 = totalHands == 0 ? 0.0 : ((double) net / bb) * (100.0 / totalHands);
            double roi = inv == 0 ? 0.0 : (net * 100.0) / inv;

            long prevBr = startBankroll.get(p.id());
            p.recordSimulation(net, hp, hw, 0, 0, 0);

            standings.add(tracker.buildBotStats(
                    p, prevBr, p.bankroll(), inv, fin, net,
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
            BotSimulationStats top = standings.get(0);
            highlights.add("Chip Leader: " + top.botName() + " (" + formatSigned(top.netChips()) + ", " + top.bbPer100() + " BB/100)");
            BotSimulationStats mostWins = standings.stream()
                    .max(Comparator.comparingInt(BotSimulationStats::handsWon))
                    .orElse(top);
            highlights.add("Most Hands Won: " + mostWins.botName() + " (" + mostWins.handsWon() + " hands, " + mostWins.handWinPercent() + "%)");
        }
        double sdPct = actualHands == 0 ? 0.0 : round2((tracker.totalShowdowns * 100.0) / actualHands);
        highlights.add("Hands Played: " + actualHands + " | Reached Showdown: " + tracker.totalShowdowns + " (" + sdPct + "%)");

        return new SimulationSummary(
                store.nextSimulationId(),
                "CASH",
                System.currentTimeMillis(),
                elapsedMs,
                round2(hps),
                actualHands,
                0,
                tracker.totalShowdowns,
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
                tracker.buildCategoryStats(),
                tracker.buildTopPots(),
                collectNeuralReads(botMap, profiles),
                highlights
        );
    }

    private SimulationSummary runSitAndGo(SimulationRequest req, List<BotProfile> profiles, long masterSeed) {
        int tourneyCount = Math.max(1, Math.min(500, req.tournamentCount()));
        long buyIn = Math.max(10, req.buyIn());
        long startingChips = Math.max(100, req.startingStack());
        String speed = (req.blindSpeed() == null || req.blindSpeed().isBlank()) ? "TURBO" : req.blindSpeed().toUpperCase();
        int handsPerLevel = Math.max(1, Math.min(100, req.handsPerLevel()));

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
        TelemetryTracker tracker = new TelemetryTracker(profiles);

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

                playCurrentHand(engine, botMap);

                List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                        ? engine.getSnapshot().winnerIds()
                        : List.of();
                for (String winnerId : winners) {
                    tracker.handsWon.merge(winnerId, 1, Integer::sum);
                }

                List<GameEvent> events = engine.drainEvents();
                tracker.consumeHandEvents(totalHandsPlayed, currentBb, events, winners);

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
                    .sorted(Comparator.comparingLong(s -> s.stack()))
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
            int hp = tracker.handsPlayed.get(p.id());
            int hw = tracker.handsWon.get(p.id());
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

            standings.add(tracker.buildBotStats(
                    p, prevBr, p.bankroll(), inv, wonChips, net,
                    round2(bb100), round2(roi), round2(handWinPct),
                    tourneyCount, tw, round2(sngWinPct), itm, round2(itmPct), round2(avgPlace)
            ));
        }

        if (singleSngMode) {
            highlights.sort(Comparator.naturalOrder());
            standings.sort(Comparator.comparingDouble(BotSimulationStats::avgFinishPlace));
        } else {
            standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());
            BotSimulationStats top = standings.get(0);
            highlights.add("Series Champion: " + top.botName() + " (" + top.tournamentsWon() + "/" + tourneyCount + " wins, ROI: " + top.roiPercent() + "%)");
            highlights.add("Tournaments: " + tourneyCount + ", Buy-in: " + buyIn + ", Prize Pool/SNG: " + totalPrizePool);
            highlights.add("Blind Speed: " + speed + " (every " + handsPerLevel + " hands)");
        }

        double sdPct = totalHandsPlayed == 0 ? 0.0 : round2((tracker.totalShowdowns * 100.0) / totalHandsPlayed);

        List<ChartSeries> chartSeries = profiles.stream()
                .map(p -> new ChartSeries(p.id(), p.name(), p.type(), seriesData.get(p.id())))
                .toList();

        return new SimulationSummary(
                store.nextSimulationId(),
                "SNG",
                System.currentTimeMillis(),
                elapsedMs,
                round2(hps),
                totalHandsPlayed,
                tourneyCount,
                tracker.totalShowdowns,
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
                tracker.buildCategoryStats(),
                tracker.buildTopPots(),
                collectNeuralReads(botMap, profiles),
                highlights
        );
    }

    private static final class TelemetryTracker {
        final Map<String, String> names = new HashMap<>();
        final Map<String, Integer> handsPlayed = new HashMap<>();
        final Map<String, Integer> handsWon = new HashMap<>();
        final Map<String, Integer> vpipHands = new HashMap<>();
        final Map<String, Integer> pfrHands = new HashMap<>();
        final Map<String, Integer> threeBetOpps = new HashMap<>();
        final Map<String, Integer> threeBetMade = new HashMap<>();
        final Map<String, Integer> aggressiveActions = new HashMap<>();
        final Map<String, Integer> callActions = new HashMap<>();
        final Map<String, Integer> allIns = new HashMap<>();
        final Map<String, Integer> showdownsReached = new HashMap<>();
        final Map<String, Integer> showdownsWon = new HashMap<>();

        // Постфлоп метрики
        final Map<String, Integer> flopsSeen = new HashMap<>();
        final Map<String, Integer> wonWhenSawFlop = new HashMap<>();
        final Map<String, Integer> cbetFlopOpps = new HashMap<>();
        final Map<String, Integer> cbetFlopMade = new HashMap<>();
        final Map<String, Integer> facedCbetFlop = new HashMap<>();
        final Map<String, Integer> foldedCbetFlop = new HashMap<>();

        final Map<String, Integer> flopActionsTotal = new HashMap<>();
        final Map<String, Integer> flopActionsAggro = new HashMap<>();
        final Map<String, Integer> turnActionsTotal = new HashMap<>();
        final Map<String, Integer> turnActionsAggro = new HashMap<>();
        final Map<String, Integer> riverActionsTotal = new HashMap<>();
        final Map<String, Integer> riverActionsAggro = new HashMap<>();

        final Map<String, Integer> facedRiverBet = new HashMap<>();
        final Map<String, Integer> foldedRiverBet = new HashMap<>();

        final Map<String, Long> biggestPot = new HashMap<>();
        final Map<String, Integer> bestScore = new HashMap<>();
        final Map<String, String> bestDesc = new HashMap<>();

        final Map<String, Integer> winningCategories = new LinkedHashMap<>();
        final List<BigPotEntry> topPots = new ArrayList<>();
        int totalShowdowns = 0;

        TelemetryTracker(List<BotProfile> profiles) {
            for (BotProfile p : profiles) {
                String id = p.id();
                names.put(id, p.name());
                handsPlayed.put(id, 0);
                handsWon.put(id, 0);
                vpipHands.put(id, 0);
                pfrHands.put(id, 0);
                threeBetOpps.put(id, 0);
                threeBetMade.put(id, 0);
                aggressiveActions.put(id, 0);
                callActions.put(id, 0);
                allIns.put(id, 0);
                showdownsReached.put(id, 0);
                showdownsWon.put(id, 0);

                flopsSeen.put(id, 0);
                wonWhenSawFlop.put(id, 0);
                cbetFlopOpps.put(id, 0);
                cbetFlopMade.put(id, 0);
                facedCbetFlop.put(id, 0);
                foldedCbetFlop.put(id, 0);

                flopActionsTotal.put(id, 0);
                flopActionsAggro.put(id, 0);
                turnActionsTotal.put(id, 0);
                turnActionsAggro.put(id, 0);
                riverActionsTotal.put(id, 0);
                riverActionsAggro.put(id, 0);

                facedRiverBet.put(id, 0);
                foldedRiverBet.put(id, 0);

                biggestPot.put(id, 0L);
                bestScore.put(id, -1);
                bestDesc.put(id, "—");
            }
        }

        void consumeHandEvents(int globalHandNum, long bigBlind, List<GameEvent> events, List<String> winners) {
            Set<String> participants = new HashSet<>();
            Set<String> foldedPreflop = new HashSet<>();
            Set<String> vpipThisHand = new HashSet<>();
            Set<String> pfrThisHand = new HashSet<>();
            Set<String> threeBetOppThisHand = new HashSet<>();
            Set<String> threeBetMadeThisHand = new HashSet<>();

            Set<String> facedFlopCBetThisHand = new HashSet<>();
            Set<String> foldedFlopCBetThisHand = new HashSet<>();
            Set<String> facedRiverBetThisHand = new HashSet<>();
            Set<String> foldedRiverBetThisHand = new HashSet<>();

            Map<String, String> showdownCats = new HashMap<>();

            long highestPreflopBet = bigBlind;
            int preflopRaiseCount = 0;
            String preflopAggressor = null;

            boolean sawFlop = false;
            boolean flopBetOccurred = false;
            boolean cbetOppRecorded = false;
            boolean flopCBetActive = false;
            boolean flopRaisedAfterCBet = false;
            boolean riverBetActive = false;
            boolean reachedShowdown = false;

            for (GameEvent ev : events) {
                if (ev instanceof GameEvent.HandStarted hs) {
                    for (String pid : hs.participantIds()) {
                        participants.add(pid);
                        handsPlayed.merge(pid, 1, Integer::sum);
                    }
                } else if (ev instanceof GameEvent.StreetDealt sd) {
                    if (sd.phase() == GamePhase.FLOP) {
                        sawFlop = true;
                    }
                } else if (ev instanceof GameEvent.PlayerActed pa) {
                    String pid = pa.playerId();
                    ActionType act = pa.action();
                    boolean isBetOrRaise = act == ActionType.BET || act == ActionType.RAISE
                            || (act == ActionType.ALL_IN && pa.addedAmount() > 0);

                    if (pa.phase() == GamePhase.PRE_FLOP) {
                        if (act == ActionType.FOLD) {
                            foldedPreflop.add(pid);
                        }
                        if (act == ActionType.CALL || act == ActionType.BET
                                || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                            vpipThisHand.add(pid);
                        }
                        if (preflopRaiseCount == 1) {
                            threeBetOppThisHand.add(pid);
                        }
                        boolean isPreflopRaise = act == ActionType.RAISE || act == ActionType.BET
                                || (act == ActionType.ALL_IN && pa.totalStreetBet() > highestPreflopBet);
                        if (isPreflopRaise) {
                            pfrThisHand.add(pid);
                            if (preflopRaiseCount == 1) {
                                threeBetMadeThisHand.add(pid);
                            }
                            preflopRaiseCount++;
                            preflopAggressor = pid;
                            highestPreflopBet = Math.max(highestPreflopBet, pa.totalStreetBet());
                        }
                    } else if (pa.phase() == GamePhase.FLOP) {
                        flopActionsTotal.merge(pid, 1, Integer::sum);
                        if (isBetOrRaise) {
                            flopActionsAggro.merge(pid, 1, Integer::sum);
                        }

                        if (!flopBetOccurred && preflopAggressor != null && pid.equals(preflopAggressor) && !cbetOppRecorded) {
                            cbetOppRecorded = true;
                            cbetFlopOpps.merge(pid, 1, Integer::sum);
                            if (isBetOrRaise) {
                                cbetFlopMade.merge(pid, 1, Integer::sum);
                                flopCBetActive = true;
                            }
                        } else if (flopCBetActive && !flopRaisedAfterCBet && !pid.equals(preflopAggressor)) {
                            facedFlopCBetThisHand.add(pid);
                            if (act == ActionType.FOLD) {
                                foldedFlopCBetThisHand.add(pid);
                            }
                            if (act == ActionType.RAISE || (act == ActionType.ALL_IN && pa.addedAmount() > 0)) {
                                flopRaisedAfterCBet = true;
                            }
                        }

                        if (isBetOrRaise) {
                            flopBetOccurred = true;
                        }
                    } else if (pa.phase() == GamePhase.TURN) {
                        turnActionsTotal.merge(pid, 1, Integer::sum);
                        if (isBetOrRaise) {
                            turnActionsAggro.merge(pid, 1, Integer::sum);
                        }
                    } else if (pa.phase() == GamePhase.RIVER) {
                        riverActionsTotal.merge(pid, 1, Integer::sum);
                        if (isBetOrRaise) {
                            riverActionsAggro.merge(pid, 1, Integer::sum);
                        }

                        if (riverBetActive) {
                            if (act == ActionType.FOLD || act == ActionType.CALL
                                    || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                                facedRiverBetThisHand.add(pid);
                                if (act == ActionType.FOLD) {
                                    foldedRiverBetThisHand.add(pid);
                                }
                            }
                        }
                        if (isBetOrRaise) {
                            riverBetActive = true;
                        }
                    }

                    if (act == ActionType.BET || act == ActionType.RAISE || act == ActionType.ALL_IN) {
                        aggressiveActions.merge(pid, 1, Integer::sum);
                    } else if (act == ActionType.CALL) {
                        callActions.merge(pid, 1, Integer::sum);
                    }
                    if (pa.isAllIn()) {
                        allIns.merge(pid, 1, Integer::sum);
                    }
                } else if (ev instanceof GameEvent.ShowdownRevealed sr) {
                    reachedShowdown = true;
                    showdownsReached.merge(sr.playerId(), 1, Integer::sum);
                    showdownCats.put(sr.playerId(), sr.category().displayName());
                    if (sr.score() > bestScore.getOrDefault(sr.playerId(), -1)) {
                        bestScore.put(sr.playerId(), sr.score());
                        bestDesc.put(sr.playerId(), sr.description());
                    }
                } else if (ev instanceof GameEvent.PotAwarded pa) {
                    biggestPot.merge(pa.playerId(), pa.awardedAmount(), Math::max);

                    String catLabel = showdownCats.containsKey(pa.playerId())
                            ? showdownCats.get(pa.playerId())
                            : "No Showdown (Fold)";
                    winningCategories.merge(catLabel, 1, Integer::sum);

                    recordBigPot(globalHandNum, names.getOrDefault(pa.playerId(), pa.playerId()),
                            pa.awardedAmount(), pa.winningHandDescription());
                }
            }

            for (String pid : vpipThisHand) vpipHands.merge(pid, 1, Integer::sum);
            for (String pid : pfrThisHand) pfrHands.merge(pid, 1, Integer::sum);
            for (String pid : threeBetOppThisHand) threeBetOpps.merge(pid, 1, Integer::sum);
            for (String pid : threeBetMadeThisHand) threeBetMade.merge(pid, 1, Integer::sum);
            for (String pid : facedFlopCBetThisHand) facedCbetFlop.merge(pid, 1, Integer::sum);
            for (String pid : foldedFlopCBetThisHand) foldedCbetFlop.merge(pid, 1, Integer::sum);
            for (String pid : facedRiverBetThisHand) facedRiverBet.merge(pid, 1, Integer::sum);
            for (String pid : foldedRiverBetThisHand) foldedRiverBet.merge(pid, 1, Integer::sum);

            if (sawFlop) {
                for (String pid : participants) {
                    if (!foldedPreflop.contains(pid)) {
                        flopsSeen.merge(pid, 1, Integer::sum);
                        if (winners.contains(pid)) {
                            wonWhenSawFlop.merge(pid, 1, Integer::sum);
                        }
                    }
                }
            }

            if (reachedShowdown) {
                totalShowdowns++;
                for (String w : winners) {
                    if (showdownCats.containsKey(w)) {
                        showdownsWon.merge(w, 1, Integer::sum);
                    }
                }
            }
        }

        private void recordBigPot(int handNumber, String winnerName, long amount, String desc) {
            if (topPots.size() >= 8 && amount <= topPots.get(topPots.size() - 1).potAmount()) {
                return;
            }
            topPots.add(new BigPotEntry(handNumber, winnerName, amount, desc));
            topPots.sort(Comparator.comparingLong(BigPotEntry::potAmount).reversed());
            if (topPots.size() > 8) {
                topPots.remove(topPots.size() - 1);
            }
        }

        BotSimulationStats buildBotStats(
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
            String id = p.id();
            int hp = handsPlayed.get(id);
            int hw = handsWon.get(id);
            int sdR = showdownsReached.get(id);
            int sdW = showdownsWon.get(id);
            int agg = aggressiveActions.get(id);
            int calls = callActions.get(id);

            double vpipPct = pct(vpipHands.get(id), hp);
            double pfrPct = pct(pfrHands.get(id), hp);
            double threeBetPct = pct(threeBetMade.get(id), threeBetOpps.get(id));
            double af = calls == 0 ? agg : round2((double) agg / calls);
            double wtsdPct = pct(sdR, hp);
            double wsdPct = pct(sdW, sdR);
            double wwsfPct = pct(wonWhenSawFlop.get(id), flopsSeen.get(id));
            double cbetPct = pct(cbetFlopMade.get(id), cbetFlopOpps.get(id));
            double foldCbetPct = pct(foldedCbetFlop.get(id), facedCbetFlop.get(id));
            double flopAfq = pct(flopActionsAggro.get(id), flopActionsTotal.get(id));
            double turnAfq = pct(turnActionsAggro.get(id), turnActionsTotal.get(id));
            double riverAfq = pct(riverActionsAggro.get(id), riverActionsTotal.get(id));
            double foldRiverPct = pct(foldedRiverBet.get(id), facedRiverBet.get(id));

            return new BotSimulationStats(
                    id, p.name(), p.type(),
                    prevBr, newBr, inv, fin, net,
                    bb100, roi,
                    hp, hw, winPct,
                    vpipPct, pfrPct, threeBetPct, af,
                    wtsdPct, wsdPct, wwsfPct,
                    cbetPct, foldCbetPct,
                    flopAfq, turnAfq, riverAfq, foldRiverPct,
                    allIns.get(id), bestDesc.get(id),
                    tourneysPlayed, tourneysWon, sngWinPct, itm, itmPct, avgPlace,
                    biggestPot.get(id)
            );
        }

        private static double pct(int num, int den) {
            return den == 0 ? 0.0 : round2((num * 100.0) / den);
        }

        List<CategoryStat> buildCategoryStats() {
            int total = winningCategories.values().stream().mapToInt(Integer::intValue).sum();
            if (total == 0) return List.of();
            return winningCategories.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .map(e -> new CategoryStat(e.getKey(), e.getValue(), round2((e.getValue() * 100.0) / total)))
                    .toList();
        }

        List<BigPotEntry> buildTopPots() {
            return List.copyOf(topPots);
        }
    }

    private static void playCurrentHand(TableEngine engine, Map<String, PokerBot> botMap) {
        int guard = 0;
        while (engine.phase().isBettingPhase() && guard++ < 500) {
            String activeId = engine.activePlayerId();
            if (activeId == null) break;
            PokerBot bot = botMap.get(activeId);
            PlayerView view = engine.getPlayerView(activeId);
            try {
                PlayerAction action = bot.decide(view);
                engine.applyAction(action);
            } catch (GameException ex) {
                LegalActions legal = view.legalActions();
                if (legal.canCheck()) engine.applyAction(PlayerAction.check(activeId));
                else if (legal.canCall()) engine.applyAction(PlayerAction.call(activeId));
                else engine.applyAction(PlayerAction.fold(activeId));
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