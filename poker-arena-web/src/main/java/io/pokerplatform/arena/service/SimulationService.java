package io.pokerplatform.arena.service;

import io.pokerplatform.arena.bot.ConfigurableBot;
import io.pokerplatform.arena.model.ArenaModels.BotProfile;
import io.pokerplatform.arena.model.ArenaModels.BotSimulationStats;
import io.pokerplatform.arena.model.ArenaModels.ChartSeries;
import io.pokerplatform.arena.model.ArenaModels.SimulationRequest;
import io.pokerplatform.arena.model.ArenaModels.SimulationSummary;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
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
import io.pokerplatform.engine.view.TableSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Запускает симуляции Cash Game и Sit & Go турниров напрямую через TableEngine,
 * собирает детальную статистику и ряды данных для графиков, обновляя банкроллы ботов.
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
        Map<String, Integer> handsPlayedByBot = new HashMap<>();
        Map<String, Integer> handsWonByBot = new HashMap<>();
        Map<String, Long> biggestPotByBot = new HashMap<>();

        TableConfig config = TableConfig.cashGame("arena-cash", profiles.size(), sb, bb, defaultStack);
        TableEngine engine = new TableEngine(config);

        for (int i = 0; i < profiles.size(); i++) {
            BotProfile p = profiles.get(i);
            long seatStack = useBotBankroll ? p.bankroll() : defaultStack;
            PokerBot bot = ConfigurableBot.instantiate(
                    p.id(), p.name(), p.type(),
                    p.tightness(), p.aggression(), p.bluffFrequency(),
                    rng.nextLong()
            );
            botMap.put(p.id(), bot);
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), seatStack);
            handsPlayedByBot.put(p.id(), 0);
            handsWonByBot.put(p.id(), 0);
            biggestPotByBot.put(p.id(), 0L);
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
                        long rebuyAmt = useBotBankroll ? defaultStack : defaultStack;
                        engine.rebuy(seat.playerId(), rebuyAmt);
                        invested.merge(seat.playerId(), rebuyAmt, Long::sum);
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
                    handsPlayedByBot.merge(seat.playerId(), 1, Integer::sum);
                }
            }

            playCurrentHand(engine, botMap);

            if (engine.phase() == GamePhase.HAND_COMPLETE) {
                for (String winnerId : engine.getSnapshot().winnerIds()) {
                    handsWonByBot.merge(winnerId, 1, Integer::sum);
                }
            }

            for (GameEvent ev : engine.drainEvents()) {
                if (ev instanceof GameEvent.PotAwarded pa) {
                    biggestPotByBot.merge(pa.playerId(), pa.awardedAmount(), Math::max);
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
            int hp = handsPlayedByBot.get(p.id());
            int hw = handsWonByBot.get(p.id());
            double winPct = hp == 0 ? 0.0 : (hw * 100.0) / hp;
            double bb100 = totalHands == 0 ? 0.0 : ((double) net / bb) * (100.0 / totalHands);
            double roi = inv == 0 ? 0.0 : (net * 100.0) / inv;

            long prevBr = startBankroll.get(p.id());
            p.recordSimulation(net, hp, hw, 0, 0, 0);

            standings.add(new BotSimulationStats(
                    p.id(), p.name(), p.type(),
                    prevBr, p.bankroll(),
                    inv, fin, net,
                    round2(bb100), round2(roi),
                    hp, hw, round2(winPct),
                    0, 0, 0.0,
                    0, 0.0, 0.0,
                    biggestPotByBot.get(p.id())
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
        highlights.add("Сыграно раздач: " + actualHands + (autoRebuy ? " (с авто-докупкой)" : " (без докупки)"));

        return new SimulationSummary(
                store.nextSimulationId(),
                "CASH",
                System.currentTimeMillis(),
                elapsedMs,
                round2(hps),
                actualHands,
                0,
                sb,
                bb,
                defaultStack,
                "CASH",
                masterSeed,
                standings,
                chartLabels,
                "Чистый выигрыш (фишки)",
                chartSeries,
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
        Map<String, Integer> handsPlayedByBot = new HashMap<>();
        Map<String, Integer> handsWonByBot = new HashMap<>();
        Map<String, Integer> tourneyWinsByBot = new HashMap<>();
        Map<String, Integer> itmByBot = new HashMap<>();
        Map<String, Long> placeSumByBot = new HashMap<>();
        Map<String, Long> biggestPotByBot = new HashMap<>();

        for (BotProfile p : profiles) {
            botMap.put(p.id(), ConfigurableBot.instantiate(
                    p.id(), p.name(), p.type(),
                    p.tightness(), p.aggression(), p.bluffFrequency(),
                    rng.nextLong()
            ));
            startBankroll.put(p.id(), p.bankroll());
            invested.put(p.id(), 0L);
            prizesWon.put(p.id(), 0L);
            handsPlayedByBot.put(p.id(), 0);
            handsWonByBot.put(p.id(), 0);
            tourneyWinsByBot.put(p.id(), 0);
            itmByBot.put(p.id(), 0);
            placeSumByBot.put(p.id(), 0L);
            biggestPotByBot.put(p.id(), 0L);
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

            // Сдвигаем посадку по кругу между турнирами для честности позиций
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
                        handsPlayedByBot.merge(seat.playerId(), 1, Integer::sum);
                    }
                }

                playCurrentHand(engine, botMap);

                if (engine.phase() == GamePhase.HAND_COMPLETE) {
                    for (String winnerId : engine.getSnapshot().winnerIds()) {
                        handsWonByBot.merge(winnerId, 1, Integer::sum);
                    }
                }

                List<String> bustedThisHand = new ArrayList<>();
                for (GameEvent ev : engine.drainEvents()) {
                    if (ev instanceof GameEvent.PotAwarded pa) {
                        biggestPotByBot.merge(pa.playerId(), pa.awardedAmount(), Math::max);
                    } else if (ev instanceof GameEvent.PlayerEliminated pe) {
                        bustedThisHand.add(pe.playerId());
                    }
                }

                // Официальное правило: если вылетели в одной раздаче, выше место у того, кто начинал раздачу с большим стеком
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

            // Добавляем оставшихся игроков с фишками (победитель — последним)
            engine.getSnapshot().seats().stream()
                    .filter(s -> !eliminationOrder.contains(s.playerId()))
                    .sorted(Comparator.comparingLong(TableSnapshot.FullSeatSnapshot::stack))
                    .forEach(s -> eliminationOrder.add(s.playerId()));

            int n = eliminationOrder.size();
            for (int idx = 0; idx < n; idx++) {
                String pid = eliminationOrder.get(idx);
                int place = n - idx; // 1 = победитель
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
            int hp = handsPlayedByBot.get(p.id());
            int hw = handsWonByBot.get(p.id());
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

            standings.add(new BotSimulationStats(
                    p.id(), p.name(), p.type(),
                    prevBr, p.bankroll(),
                    inv, wonChips, net,
                    round2(bb100), round2(roi),
                    hp, hw, round2(handWinPct),
                    tourneyCount, tw, round2(sngWinPct),
                    itm, round2(itmPct), round2(avgPlace),
                    biggestPotByBot.get(p.id())
            ));
        }

        if (singleSngMode) {
            highlights.sort(Comparator.naturalOrder());
        } else {
            standings.sort(Comparator.comparingLong(BotSimulationStats::netChips).reversed());
            BotSimulationStats top = standings.get(0);
            highlights.add("Чемпион серии: " + top.botName() + " (побед: " + top.tournamentsWon() + "/" + tourneyCount + ", ROI: " + top.roiPercent() + "%)");
            highlights.add("Всего турниров: " + tourneyCount + ", бай-ин: " + buyIn + ", призовой пул за турнир: " + totalPrizePool);
            highlights.add("Скорость блайндов: " + speed + " (смена каждые " + handsPerLevel + " раздач)");
        }
        if (!singleSngMode) {
            // уже отсортировано по netChips
        } else {
            standings.sort(Comparator.comparingDouble(BotSimulationStats::avgFinishPlace));
        }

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
                initialLevel.smallBlind(),
                initialLevel.bigBlind(),
                buyIn,
                speed,
                masterSeed,
                standings,
                chartLabels,
                singleSngMode ? "Стек в турнире (фишки)" : "Кумулятивный профит (фишки)",
                chartSeries,
                highlights
        );
    }

    private static void playCurrentHand(TableEngine engine, Map<String, PokerBot> botMap) {
        int guard = 0;
        while (engine.phase().isBettingPhase() && guard++ < 500) {
            String activeId = engine.activePlayerId();
            if (activeId == null) {
                break;
            }
            PokerBot bot = botMap.get(activeId);
            PlayerView view = engine.getPlayerView(activeId);
            try {
                PlayerAction action = bot.decide(view);
                engine.applyAction(action);
            } catch (GameException ex) {
                // Безопасный fallback, если кастомный бот вернул некорректное действие
                LegalActions legal = view.legalActions();
                if (legal.canCheck()) {
                    engine.applyAction(PlayerAction.check(activeId));
                } else if (legal.canCall()) {
                    engine.applyAction(PlayerAction.call(activeId));
                } else {
                    engine.applyAction(PlayerAction.fold(activeId));
                }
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
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return 0.0;
        }
        return Math.round(v * 100.0) / 100.0;
    }

    private static String formatSigned(long v) {
        return v >= 0 ? "+" + v : String.valueOf(v);
    }
}