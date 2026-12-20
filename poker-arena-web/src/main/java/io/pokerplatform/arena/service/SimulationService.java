package io.pokerplatform.arena.service;

import io.pokerplatform.arena.bot.ConfigurableBot;
import io.pokerplatform.arena.model.ArenaModels.BigPotEntry;
import io.pokerplatform.arena.model.ArenaModels.BotProfile;
import io.pokerplatform.arena.model.ArenaModels.BotSimulationStats;
import io.pokerplatform.arena.model.ArenaModels.CategoryStat;
import io.pokerplatform.arena.model.ArenaModels.ChartSeries;
import io.pokerplatform.arena.model.ArenaModels.SimulationRequest;
import io.pokerplatform.arena.model.ArenaModels.SimulationSummary;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GameException;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.BlindStructure;
import io.pokerplatform.engine.tournament.Payout;
import io.pokerplatform.engine.tournament.PrizeStructure;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralPokerBot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Запускает симуляции Cash Game и Sit & Go турниров напрямую через TableEngine,
 * собирает покерную HUD-статистику (VPIP, PFR, AF, WTSD, W$SD) и данные для SVG-графиков.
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
            if (net == null) {
                throw new IllegalStateException("Веса нейросети для бота " + p.name() + " не найдены");
            }
            return new NeuralPokerBot(p.id(), p.name(), net, 0.35f, seed);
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

            for (var seat : engine.getSnapshot().seats()) {
                if (seat.status().isInHand()) {
                    tracker.handsPlayed.merge(seat.playerId(), 1, Integer::sum);
                }
            }

            playCurrentHand(engine, botMap);

            List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                    ? engine.getSnapshot().winnerIds()
                    : List.of();
            for (String winnerId : winners) {
                tracker.handsWon.merge(winnerId, 1, Integer::sum);
            }

            tracker.consumeHandEvents(actualHands, engine.drainEvents(), winners);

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
            highlights.add("Лидер по фишкам: " + top.botName() + " (" + formatSigned(top.netChips()) + ", " + top.bbPer100() + " BB/100)");
            BotSimulationStats mostWins = standings.stream()
                    .max(Comparator.comparingInt(BotSimulationStats::handsWon))
                    .orElse(top);
            highlights.add("Больше всего раздач выиграл: " + mostWins.botName() + " (" + mostWins.handsWon() + " раздач, " + mostWins.handWinPercent() + "%)");
        }
        double sdPct = actualHands == 0 ? 0.0 : round2((tracker.totalShowdowns * 100.0) / actualHands);
        highlights.add("Сыграно раздач: " + actualHands + " | Дошло до вскрытия: " + tracker.totalShowdowns + " (" + sdPct + "%)");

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
                "Чистый выигрыш (фишки)",
                chartSeries,
                tracker.buildCategoryStats(),
                tracker.buildTopPots(),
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
                        "У бота \"" + p.name() + "\" недостаточно банкролла (" + p.bankroll() + ") для бай-ина SNG (" + buyIn + "). Пополните банкролл."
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

            while (engine.canStartHand() && sngHands < safetyMaxHands) {
                if (sngHands > 0 && sngHands % handsPerLevel == 0) {
                    BlindLevel lvl = blinds.levelAt(sngHands / handsPerLevel);
                    engine.updateBlinds(lvl.smallBlind(), lvl.bigBlind(), lvl.ante());
                }

                Map<String, Long> preHandStacks = currentStacks(engine);
                engine.startHand(rng.nextLong());
                sngHands++;
                totalHandsPlayed++;

                for (var seat : engine.getSnapshot().seats()) {
                    if (seat.status().isInHand()) {
                        tracker.handsPlayed.merge(seat.playerId(), 1, Integer::sum);
                    }
                }

                playCurrentHand(engine, botMap);

                List<String> winners = engine.phase() == GamePhase.HAND_COMPLETE
                        ? engine.getSnapshot().winnerIds()
                        : List.of();
                for (String winnerId : winners) {
                    tracker.handsWon.merge(winnerId, 1, Integer::sum);
                }

                List<GameEvent> events = engine.drainEvents();
                tracker.consumeHandEvents(totalHandsPlayed, events, winners);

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
                    String prizeText = prize > 0 ? (" — приз +" + prize + " фишек") : "";
                    highlights.add(place + " место: " + bName + prizeText);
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
            highlights.add("Чемпион серии: " + top.botName() + " (побед: " + top.tournamentsWon() + "/" + tourneyCount + ", ROI: " + top.roiPercent() + "%)");
            highlights.add("Всего турниров: " + tourneyCount + ", бай-ин: " + buyIn + ", призовой пул за турнир: " + totalPrizePool);
            highlights.add("Скорость блайндов: " + speed + " (смена каждые " + handsPerLevel + " раздач)");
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
                singleSngMode ? "Стек в турнире (фишки)" : "Кумулятивный профит (фишки)",
                chartSeries,
                tracker.buildCategoryStats(),
                tracker.buildTopPots(),
                highlights
        );
    }

    private static final class TelemetryTracker {
        final Map<String, String> names = new HashMap<>();
        final Map<String, Integer> handsPlayed = new HashMap<>();
        final Map<String, Integer> handsWon = new HashMap<>();
        final Map<String, Integer> vpipHands = new HashMap<>();
        final Map<String, Integer> pfrHands = new HashMap<>();
        final Map<String, Integer> aggressiveActions = new HashMap<>();
        final Map<String, Integer> callActions = new HashMap<>();
        final Map<String, Integer> allIns = new HashMap<>();
        final Map<String, Integer> showdownsReached = new HashMap<>();
        final Map<String, Integer> showdownsWon = new HashMap<>();
        final Map<String, Long> biggestPot = new HashMap<>();
        final Map<String, Integer> bestScore = new HashMap<>();
        final Map<String, String> bestDesc = new HashMap<>();

        final Map<String, Integer> winningCategories = new LinkedHashMap<>();
        final List<BigPotEntry> topPots = new ArrayList<>();
        int totalShowdowns = 0;

        TelemetryTracker(List<BotProfile> profiles) {
            for (BotProfile p : profiles) {
                names.put(p.id(), p.name());
                handsPlayed.put(p.id(), 0);
                handsWon.put(p.id(), 0);
                vpipHands.put(p.id(), 0);
                pfrHands.put(p.id(), 0);
                aggressiveActions.put(p.id(), 0);
                callActions.put(p.id(), 0);
                allIns.put(p.id(), 0);
                showdownsReached.put(p.id(), 0);
                showdownsWon.put(p.id(), 0);
                biggestPot.put(p.id(), 0L);
                bestScore.put(p.id(), -1);
                bestDesc.put(p.id(), "—");
            }
        }

        void consumeHandEvents(int globalHandNum, List<GameEvent> events, List<String> winners) {
            Set<String> vpipThisHand = new HashSet<>();
            Set<String> pfrThisHand = new HashSet<>();
            Map<String, String> showdownCats = new HashMap<>();
            boolean reachedShowdown = false;

            for (GameEvent ev : events) {
                if (ev instanceof GameEvent.PlayerActed pa) {
                    if (pa.phase() == GamePhase.PRE_FLOP) {
                        if (pa.action() == ActionType.CALL || pa.action() == ActionType.BET
                                || pa.action() == ActionType.RAISE || pa.action() == ActionType.ALL_IN) {
                            vpipThisHand.add(pa.playerId());
                        }
                        if (pa.action() == ActionType.RAISE || pa.action() == ActionType.BET
                                || pa.action() == ActionType.ALL_IN) {
                            pfrThisHand.add(pa.playerId());
                        }
                    }
                    if (pa.action() == ActionType.BET || pa.action() == ActionType.RAISE || pa.action() == ActionType.ALL_IN) {
                        aggressiveActions.merge(pa.playerId(), 1, Integer::sum);
                    } else if (pa.action() == ActionType.CALL) {
                        callActions.merge(pa.playerId(), 1, Integer::sum);
                    }
                    if (pa.isAllIn()) {
                        allIns.merge(pa.playerId(), 1, Integer::sum);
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
                            : "Без вскрытия (фолд)";
                    winningCategories.merge(catLabel, 1, Integer::sum);

                    recordBigPot(globalHandNum, names.getOrDefault(pa.playerId(), pa.playerId()),
                            pa.awardedAmount(), pa.winningHandDescription());
                }
            }

            for (String pid : vpipThisHand) vpipHands.merge(pid, 1, Integer::sum);
            for (String pid : pfrThisHand) pfrHands.merge(pid, 1, Integer::sum);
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
            int hp = handsPlayed.get(p.id());
            int hw = handsWon.get(p.id());
            int sdR = showdownsReached.get(p.id());
            int sdW = showdownsWon.get(p.id());
            int agg = aggressiveActions.get(p.id());
            int calls = callActions.get(p.id());

            double vpipPct = hp == 0 ? 0.0 : round2((vpipHands.get(p.id()) * 100.0) / hp);
            double pfrPct = hp == 0 ? 0.0 : round2((pfrHands.get(p.id()) * 100.0) / hp);
            double af = calls == 0 ? agg : round2((double) agg / calls);
            double wtsdPct = hp == 0 ? 0.0 : round2((sdR * 100.0) / hp);
            double wsdPct = sdR == 0 ? 0.0 : round2((sdW * 100.0) / sdR);

            return new BotSimulationStats(
                    p.id(), p.name(), p.type(),
                    prevBr, newBr, inv, fin, net,
                    bb100, roi,
                    hp, hw, winPct,
                    vpipPct, pfrPct, af, wtsdPct, wsdPct,
                    allIns.get(p.id()), bestDesc.get(p.id()),
                    tourneysPlayed, tourneysWon, sngWinPct, itm, itmPct, avgPlace,
                    biggestPot.get(p.id())
            );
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
}