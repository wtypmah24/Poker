package io.pokerplatform.nn;

import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.GtoMathBot;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.bots.RuleBasedBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GameException;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.nn.TrainingModels.EvalCheckpoint;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Сбалансированный адаптивный RL-тренер (v4):
 * - 50% GTO_MATH + 25% AlphaHoldem-v2/LimpTrapper + 25% Station/Nit/Maniac;
 * - чистая оценка без шумных маньяков (50% GTO + 50% GTO+v2);
 * - жёсткий контроль VPIP (12%..32%) при сохранении bestNet и KL-якорь 0.16f.
 */
public final class NeuralTrainer {
    private static final long SB = 10;
    private static final long BB = 20;
    private static final long STACK = 2000;
    private static final int TRAIN_MC_TRIALS = 64;
    private static final int SESSION_LENGTH = 150;

    private NeuralTrainer() {
    }

    public static ActorCriticNetwork train(
            TrainingConfig cfg,
            AtomicBoolean stopFlag,
            Consumer<TrainingProgress> onProgress
    ) {
        int tableSize = cfg.tableSize() >= 6 ? 6 : 2;
        int s1Hands = Math.max(200, cfg.stage1Hands());
        int s2Hands = Math.max(0, cfg.stage2Hands());
        int totalHands = s1Hands + s2Hands;
        int evalInterval = Math.max(200, cfg.evalInterval());
        int evalPairs = Math.max(100, cfg.evalHands() / 2);
        long seed = cfg.seed() == 0 ? System.currentTimeMillis() : cfg.seed();
        Random rng = new Random(seed);

        ActorCriticNetwork v2TrapperAnchor = tryLoadV2Model();

        ActorCriticNetwork net = new ActorCriticNetwork(
                FeatureExtractor.CURRENT_FEATURES,
                cfg.hidden1(),
                cfg.hidden2(),
                FeatureExtractor.ACTION_COUNT,
                false,
                seed
        );

        List<EvalCheckpoint> checkpoints = new ArrayList<>();
        long[] actionCounts = new long[FeatureExtractor.ACTION_COUNT];

        long startNs = System.nanoTime();
        double baselineBb100;
        double stage1Bb100 = 0.0;
        double bestBb100 = -9999.0;
        ActorCriticNetwork bestNet = net.copySnapshot();
        ActorCriticNetwork refAnchor = null;
        double lastPolicyLoss = 0.0;
        double lastValueLoss = 0.0;
        double lastEntropy = 1.5;

        EvalStats baseline = evaluateAdaptive(net, tableSize, evalPairs, v2TrapperAnchor);
        baselineBb100 = baseline.bb100;
        checkpoints.add(new EvalCheckpoint(
                0, "BASELINE", round2(baseline.bb100), round2(baseline.winPct),
                0, 0, 1.6, round2(baseline.vpipPct), round2(baseline.pfrPct)
        ));
        onProgress.accept(buildProgress(
                "RUNNING", "STAGE_1_VS_HEURISTIC", cfg.modelName(),
                0, totalHands, startNs, baselineBb100, baselineBb100,
                baseline, 0, 0, 1.6, actionCounts, checkpoints, null
        ));

        int warmupHands = cfg.imitationWarmup() ? Math.min(2000, s1Hands / 3) : 0;
        List<ActorCriticNetwork.TrainingStep> batch = new ArrayList<>();
        List<ActorCriticNetwork> selfPlayPool = new ArrayList<>();
        int snapshotInterval = Math.max(400, s2Hands / 6);

        int completed = 0;
        TableEngine trainEngine = null;
        Map<String, PokerBot> opponents = new HashMap<>();
        OpponentTracker trainTracker = new OpponentTracker();
        int sessionIdx = 0;

        for (int h = 1; h <= totalHands; h++) {
            if (stopFlag.get()) {
                break;
            }

            boolean isStage1 = h <= s1Hands;
            String stageName = isStage1 ? "STAGE_1_VS_HEURISTIC" : "STAGE_2_SELF_PLAY";
            boolean isWarmup = isStage1 && h <= warmupHands;

            if (trainEngine == null || (h - 1) % SESSION_LENGTH == 0 || h == s1Hands + 1) {
                sessionIdx++;
                trainTracker.reset();
                trainEngine = new TableEngine(TableConfig.cashGame("nn-train", tableSize, SB, BB, STACK));
                opponents.clear();
                trainEngine.seatPlayer(0, "nn-learner", cfg.modelName(), STACK, true);

                for (int seat = 1; seat < tableSize; seat++) {
                    String oppId = "opp-" + sessionIdx + "-" + seat;
                    PokerBot oppBot;
                    if (isStage1) {
                        oppBot = createLeagueOpponent(cfg.stage1Opponent(), oppId, sessionIdx, seat, v2TrapperAnchor, rng.nextLong());
                    } else {
                        boolean useSnapshot = !selfPlayPool.isEmpty()
                                && (tableSize == 2 ? (rng.nextDouble() < 0.40) : (seat <= 2 && sessionIdx % 2 == 0));
                        if (useSnapshot) {
                            ActorCriticNetwork snap = selfPlayPool.get(rng.nextInt(selfPlayPool.size()));
                            oppBot = new NeuralPokerBot(oppId, "Snap-" + seat, snap, 0.55f, TRAIN_MC_TRIALS, rng.nextLong());
                        } else {
                            oppBot = createLeagueOpponent(cfg.stage1Opponent(), oppId, sessionIdx, seat, v2TrapperAnchor, rng.nextLong());
                        }
                    }
                    opponents.put(oppId, oppBot);
                    trainEngine.seatPlayer(seat, oppId, oppBot.name(), STACK, true);
                }
                trainEngine.drainEvents();
            }

            for (var seat : trainEngine.getSnapshot().seats()) {
                if (seat.stack() < STACK / 2) {
                    trainEngine.rebuy(seat.playerId(), STACK - seat.stack());
                }
            }

            long preStack = getStack(trainEngine, "nn-learner");
            float progressRatio = (float) h / totalHands;
            float temp = isWarmup ? 0.70f : Math.max(0.50f, 0.85f - 0.35f * progressRatio);
            PokerBot teacher = isWarmup
                    ? new GtoMathBot("nn-learner", "GtoTeacher", rng.nextLong())
                    : null;

            List<NeuralPokerBot.DecisionStep> trajectory = new ArrayList<>();
            boolean learnerRaisedPreflop = false;
            trainEngine.startHand(rng.nextLong());

            int guard = 0;
            while (trainEngine.phase().isBettingPhase() && guard++ < 400) {
                String activeId = trainEngine.activePlayerId();
                if (activeId == null) break;
                PlayerView view = trainEngine.getPlayerView(activeId);

                if ("nn-learner".equals(activeId)) {
                    OpponentTracker.OpponentSummary oppSummary = trainTracker.snapshotFor(view, "nn-learner");
                    float[] feats = FeatureExtractor.extract(view, learnerRaisedPreflop, TRAIN_MC_TRIALS, oppSummary);
                    boolean[] mask = FeatureExtractor.legalActionMask(view, false);
                    var fp = net.forward(feats, mask, temp);

                    int bucket;
                    if (isWarmup && teacher != null) {
                        PlayerAction teacherAct = teacher.decide(view);
                        bucket = FeatureExtractor.mapActionToBucket(teacherAct, view);
                        if (!mask[bucket]) bucket = mask[1] ? 1 : 2;
                    } else {
                        bucket = ActorCriticNetwork.sampleAction(fp.probs(), mask, rng);
                    }

                    trajectory.add(new NeuralPokerBot.DecisionStep(fp, bucket));
                    actionCounts[bucket]++;
                    PlayerAction act = FeatureExtractor.toPlayerAction("nn-learner", bucket, view);
                    if (view.phase() == GamePhase.PRE_FLOP && (act.type() == ActionType.BET
                            || act.type() == ActionType.RAISE || act.type() == ActionType.ALL_IN)) {
                        learnerRaisedPreflop = true;
                    }
                    applySafe(trainEngine, activeId, view, act);
                } else {
                    PokerBot opp = opponents.get(activeId);
                    applySafe(trainEngine, activeId, view, opp.decide(view));
                }
            }

            List<GameEvent> events = trainEngine.drainEvents();
            trainTracker.observeHandEvents(BB, events);
            for (PokerBot opp : opponents.values()) {
                if (opp instanceof NeuralPokerBot nb) {
                    nb.observeHandEvents(BB, events);
                }
            }

            long postStack = getStack(trainEngine, "nn-learner");
            float scaledReward = Math.max(-5.0f, Math.min(5.0f, (float) ((postStack - preStack) / (10.0 * BB))));

            for (var step : trajectory) {
                batch.add(new ActorCriticNetwork.TrainingStep(step.forward(), step.actionBucket(), scaledReward));
            }

            int batchHandsLimit = isWarmup ? 16 : 32;
            if (h % batchHandsLimit == 0 && !batch.isEmpty()) {
                float curLr = (float) (cfg.learningRate() * (1.0 - 0.35 * progressRatio));
                float curEnt = (float) Math.max(0.03, cfg.entropyCoef());
                ActorCriticNetwork.LossMetrics lm = isWarmup
                        ? net.trainSupervisedBatch(batch, curLr, 0.01f)
                        : net.trainActorCriticBatch(batch, curLr, curEnt, refAnchor, 0.16f);
                lastPolicyLoss = lm.policyLoss();
                lastValueLoss = lm.valueLoss();
                lastEntropy = lm.entropy();
                batch.clear();
            }

            if (warmupHands > 0 && h == warmupHands) {
                refAnchor = net.copySnapshot();
            }

            if (h == s1Hands) {
                selfPlayPool.add(net.copySnapshot());
            } else if (!isStage1 && s2Hands > 0 && (h - s1Hands) % snapshotInterval == 0) {
                selfPlayPool.add(net.copySnapshot());
                if (selfPlayPool.size() > 6) {
                    selfPlayPool.remove(0);
                }
            }

            completed = h;

            if (h == warmupHands || h == s1Hands || h == totalHands || h % evalInterval == 0) {
                EvalStats eval = evaluateAdaptive(net, tableSize, evalPairs, v2TrapperAnchor);
                boolean healthyVpip = eval.vpipPct >= 12.0 && eval.vpipPct <= 32.0;
                if (h >= warmupHands && healthyVpip && eval.bb100 >= bestBb100) {
                    bestBb100 = eval.bb100;
                    bestNet = net.copySnapshot();
                }
                if (h == s1Hands) {
                    stage1Bb100 = eval.bb100;
                }
                checkpoints.add(new EvalCheckpoint(
                        h, stageName, round2(eval.bb100), round2(eval.winPct),
                        round4(lastPolicyLoss), round4(lastValueLoss), round4(lastEntropy),
                        round2(eval.vpipPct), round2(eval.pfrPct)
                ));
                onProgress.accept(buildProgress(
                        "RUNNING", stageName, cfg.modelName(),
                        completed, totalHands, startNs, baselineBb100,
                        h >= s1Hands ? stage1Bb100 : eval.bb100,
                        eval, lastPolicyLoss, lastValueLoss, lastEntropy,
                        actionCounts, checkpoints, null
                ));
            }
        }

        if (bestBb100 < -9000.0) {
            bestNet = net.copySnapshot();
        }
        EvalStats bestEval = evaluateAdaptive(bestNet, tableSize, evalPairs, v2TrapperAnchor);
        BotRegistry.setNeuralNetwork(bestNet);

        String finalStatus = stopFlag.get() ? "STOPPED" : "COMPLETED";
        onProgress.accept(buildProgress(
                finalStatus, "DONE", cfg.modelName(),
                completed, totalHands, startNs, baselineBb100,
                stage1Bb100 == 0.0 ? bestEval.bb100 : stage1Bb100,
                bestEval, lastPolicyLoss, lastValueLoss, lastEntropy,
                actionCounts, checkpoints, null
        ));
        return bestNet;
    }

    private record EvalStats(double bb100, double winPct, double vpipPct, double pfrPct) {
    }

    /**
     * Чистая оценка без маньяк-дисперсии:
     * 50% блоков против GTO_MATH + BALANCED, 50% против GTO_MATH + AlphaHoldem-v2.
     */
    private static EvalStats evaluateAdaptive(
            ActorCriticNetwork net,
            int tableSize,
            int seedPairs,
            ActorCriticNetwork v2TrapperAnchor
    ) {
        long netChips = 0;
        int handsPlayed = 0;
        int handsWon = 0;
        int vpipCount = 0;
        int pfrCount = 0;

        int blockLen = 40;
        int totalTarget = Math.max(160, seedPairs * 2);
        int blocks = Math.max(4, totalTarget / blockLen);

        for (int b = 0; b < blocks; b++) {
            boolean includeV2 = (b % 2 == 1);
            int nnSeat = (b / 2) % tableSize;

            TableEngine engine = new TableEngine(TableConfig.cashGame("nn-eval", tableSize, SB, BB, STACK));
            NeuralPokerBot nnBot = new NeuralPokerBot("nn", "EvalNN", net, 0.55f, 90, 888_000L + b);
            Map<String, PokerBot> bots = new HashMap<>();
            bots.put("nn", nnBot);

            for (int seat = 0; seat < tableSize; seat++) {
                if (seat == nnSeat) {
                    engine.seatPlayer(seat, "nn", "EvalNN", STACK, true);
                } else {
                    String oid = "eval-opp-" + b + "-" + seat;
                    long s = 900_000L + b * 31L + seat;
                    PokerBot opp;
                    if (includeV2 && seat == (nnSeat + 1) % tableSize) {
                        opp = (v2TrapperAnchor != null)
                                ? new NeuralPokerBot(oid, "EvalV2", v2TrapperAnchor, 0.25f, 0, s)
                                : ArchetypeBots.limpTrapper(oid, "EvalTrapper", s);
                    } else {
                        opp = (seat % 2 == 1)
                                ? new GtoMathBot(oid, "EvalGTO", s)
                                : new RuleBasedBot(oid, "EvalBAL", RuleBasedBot.Profile.BALANCED, s);
                    }
                    bots.put(oid, opp);
                    engine.seatPlayer(seat, oid, opp.name(), STACK, true);
                }
            }
            engine.drainEvents();

            for (int h = 0; h < blockLen; h++) {
                for (var seat : engine.getSnapshot().seats()) {
                    if (seat.stack() < STACK / 2) {
                        engine.rebuy(seat.playerId(), STACK - seat.stack());
                    }
                }
                long pre = getStack(engine, "nn");
                engine.startHand(777_000L + b * 1000L + h * 17L);
                handsPlayed++;

                int guard = 0;
                while (engine.phase().isBettingPhase() && guard++ < 400) {
                    String activeId = engine.activePlayerId();
                    if (activeId == null) break;
                    PlayerView view = engine.getPlayerView(activeId);
                    applySafe(engine, activeId, view, bots.get(activeId).decide(view));
                }

                List<GameEvent> events = engine.drainEvents();
                nnBot.observeHandEvents(BB, events);

                boolean didVpip = false;
                boolean didPfr = false;
                for (GameEvent ev : events) {
                    if (ev instanceof GameEvent.PlayerActed pa && "nn".equals(pa.playerId()) && pa.phase() == GamePhase.PRE_FLOP) {
                        if (pa.action() == ActionType.CALL || pa.action() == ActionType.BET
                                || pa.action() == ActionType.RAISE || pa.action() == ActionType.ALL_IN) {
                            didVpip = true;
                        }
                        if (pa.action() == ActionType.BET || pa.action() == ActionType.RAISE || pa.action() == ActionType.ALL_IN) {
                            didPfr = true;
                        }
                    }
                }
                if (didVpip) vpipCount++;
                if (didPfr) pfrCount++;
                if (engine.phase() == GamePhase.HAND_COMPLETE && engine.getSnapshot().winnerIds().contains("nn")) {
                    handsWon++;
                }
                long post = getStack(engine, "nn");
                netChips += (post - pre);
            }
        }

        double bb100 = handsPlayed == 0 ? 0.0 : ((double) netChips / BB) * (100.0 / handsPlayed);
        double winPct = handsPlayed == 0 ? 0.0 : (handsWon * 100.0) / handsPlayed;
        double vpipPct = handsPlayed == 0 ? 0.0 : (vpipCount * 100.0) / handsPlayed;
        double pfrPct = handsPlayed == 0 ? 0.0 : (pfrCount * 100.0) / handsPlayed;
        return new EvalStats(bb100, winPct, vpipPct, pfrPct);
    }

    private static PokerBot createLeagueOpponent(
            String oppType,
            String oppId,
            int sessionIdx,
            int seat,
            ActorCriticNetwork v2TrapperAnchor,
            long seed
    ) {
        String key = (oppType == null || oppType.isBlank()) ? "ADAPTIVE_LEAGUE" : oppType.toUpperCase();
        if ("ADAPTIVE_LEAGUE".equals(key)) {
            int theme = sessionIdx % 4;
            return switch (theme) {
                case 0, 1 -> new GtoMathBot(oppId, "Opp-GTO", seed); // 50% столов: чистый GTO
                case 2 -> (seat == 1 || seat == 3)
                        ? ((v2TrapperAnchor != null)
                        ? new NeuralPokerBot(oppId, "Opp-V2", v2TrapperAnchor, 0.25f, 0, seed)
                        : ArchetypeBots.limpTrapper(oppId, "Opp-Trapper", seed))
                        : new GtoMathBot(oppId, "Opp-GTO", seed); // 25%: GTO + ловушечный v2
                default -> switch (seat % 4) { // 25%: смешанный стол с архетипами
                    case 0 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                    case 1 -> ArchetypeBots.callingStation(oppId, "Opp-Station", seed);
                    case 2 -> ArchetypeBots.nit(oppId, "Opp-Nit", seed);
                    default -> ArchetypeBots.maniac(oppId, "Opp-Maniac", seed);
                };
            };
        }
        if ("MIXED_PRO".equals(key)) {
            return switch (seat % 4) {
                case 0, 1 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                case 2 -> new RuleBasedBot(oppId, "Opp-LAG", RuleBasedBot.Profile.LAG, seed);
                default -> new RuleBasedBot(oppId, "Opp-TAG", RuleBasedBot.Profile.TAG, seed);
            };
        }
        if ("MIXED".equals(key)) {
            return switch (seat % 3) {
                case 0 -> new RuleBasedBot(oppId, "Opp-TAG", RuleBasedBot.Profile.TAG, seed);
                case 1 -> new RuleBasedBot(oppId, "Opp-BAL", RuleBasedBot.Profile.BALANCED, seed);
                default -> new RuleBasedBot(oppId, "Opp-LAG", RuleBasedBot.Profile.LAG, seed);
            };
        }
        return BotRegistry.create(key, oppId, "Opp-" + key, seed);
    }

    private static ActorCriticNetwork tryLoadV2Model() {
        Path p = Path.of("models", "AlphaHoldem-v2.nn");
        if (Files.isRegularFile(p)) {
            try {
                return ActorCriticNetwork.load(p);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static void applySafe(TableEngine engine, String activeId, PlayerView view, PlayerAction action) {
        try {
            engine.applyAction(action);
        } catch (GameException ex) {
            LegalActions legal = view.legalActions();
            if (legal.canCheck()) engine.applyAction(PlayerAction.check(activeId));
            else if (legal.canCall()) engine.applyAction(PlayerAction.call(activeId));
            else engine.applyAction(PlayerAction.fold(activeId));
        }
    }

    private static long getStack(TableEngine engine, String playerId) {
        for (var s : engine.getSnapshot().seats()) {
            if (playerId.equals(s.playerId())) return s.stack();
        }
        return 0L;
    }

    private static TrainingProgress buildProgress(
            String status, String stage, String modelName,
            int completed, int total, long startNs,
            double baselineBb100, double stage1Bb100, EvalStats latest,
            double pLoss, double vLoss, double entropy,
            long[] actionCounts, List<EvalCheckpoint> checkpoints,
            String error
    ) {
        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = completed / (elapsedMs / 1000.0);
        double pct = total == 0 ? 100.0 : (completed * 100.0) / total;
        double best = checkpoints.stream().mapToDouble(EvalCheckpoint::bbPer100).max().orElse(latest.bb100);

        long totalAct = 0;
        for (long c : actionCounts) totalAct += c;
        List<Double> dist = new ArrayList<>(actionCounts.length);
        for (long c : actionCounts) {
            dist.add(totalAct == 0 ? 0.0 : round2((c * 100.0) / totalAct));
        }

        return new TrainingProgress(
                status, stage, modelName, null, null,
                completed, total, round2(pct),
                elapsedMs, round2(hps),
                round2(baselineBb100), round2(stage1Bb100),
                round2(latest.bb100), round2(best), round2(latest.winPct),
                round4(pLoss), round4(vLoss), round4(entropy),
                round2(latest.vpipPct), round2(latest.pfrPct),
                dist, List.copyOf(checkpoints), error
        );
    }

    private static double round2(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round4(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.round(v * 10000.0) / 10000.0;
    }
}