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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Двухэтапный RL-тренер v3:
 * - Warm-start на базе GtoMathBot;
 * - Этап 1: Actor-Critic против GtoMathBot / Pro-лиги с раздельной Critic-сетью и KL-якорем;
 * - Этап 2: Self-Play лига + GtoMathBot якорь;
 * - Дубликатная оценка против GtoMathBot + BALANCED и сохранение лучшей модели в BotRegistry.
 */
public final class NeuralTrainer {
    private static final long SB = 10;
    private static final long BB = 20;
    private static final long STACK = 2000;
    private static final int BATCH_HANDS = 64;
    private static final int TRAIN_MC_TRIALS = 64;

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
        double bestBb100;
        ActorCriticNetwork bestNet;
        ActorCriticNetwork refAnchor = null;
        double lastPolicyLoss = 0.0;
        double lastValueLoss = 0.0;
        double lastEntropy = 1.5;

        EvalStats baseline = evaluateDuplicate(net, tableSize, evalPairs);
        baselineBb100 = baseline.bb100;
        bestBb100 = baselineBb100;
        bestNet = net.copySnapshot();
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

        for (int h = 1; h <= totalHands; h++) {
            if (stopFlag.get()) {
                break;
            }

            boolean isStage1 = h <= s1Hands;
            String stageName = isStage1 ? "STAGE_1_VS_HEURISTIC" : "STAGE_2_SELF_PLAY";
            boolean isWarmup = isStage1 && h <= warmupHands;

            if (trainEngine == null || (h - 1) % 50 == 0 || h == s1Hands + 1) {
                trainEngine = new TableEngine(TableConfig.cashGame("nn-train", tableSize, SB, BB, STACK));
                opponents.clear();
                trainEngine.seatPlayer(0, "nn-learner", cfg.modelName(), STACK, true);

                for (int seat = 1; seat < tableSize; seat++) {
                    String oppId = "opp-" + seat;
                    PokerBot oppBot;
                    if (isStage1) {
                        oppBot = createStage1Opponent(cfg.stage1Opponent(), oppId, seat, rng.nextLong());
                    } else {
                        boolean useSnapshot = !selfPlayPool.isEmpty()
                                && (tableSize == 2 ? (rng.nextDouble() < 0.55) : (seat < tableSize - 2));
                        if (useSnapshot) {
                            ActorCriticNetwork snap = selfPlayPool.get(rng.nextInt(selfPlayPool.size()));
                            oppBot = new NeuralPokerBot(oppId, "Snap-" + seat, snap, 0.30f, TRAIN_MC_TRIALS, rng.nextLong());
                        } else {
                            oppBot = createStage1Opponent(cfg.stage1Opponent(), oppId, seat, rng.nextLong());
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
            NeuralPokerBot learner = new NeuralPokerBot("nn-learner", cfg.modelName(), net, temp, TRAIN_MC_TRIALS, rng.nextLong());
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
                    PlayerAction act;
                    if (isWarmup && teacher != null) {
                        float[] feats = FeatureExtractor.extract(view, learnerRaisedPreflop, TRAIN_MC_TRIALS);
                        boolean[] mask = FeatureExtractor.legalActionMask(view, false);
                        var fp = net.forward(feats, mask, temp);
                        PlayerAction teacherAct = teacher.decide(view);
                        int bucket = FeatureExtractor.mapActionToBucket(teacherAct, view);
                        if (!mask[bucket]) bucket = mask[1] ? 1 : 2;
                        trajectory.add(new NeuralPokerBot.DecisionStep(fp, bucket));
                        actionCounts[bucket]++;
                        act = FeatureExtractor.toPlayerAction("nn-learner", bucket, view);
                        if (view.phase() == GamePhase.PRE_FLOP && (act.type() == ActionType.BET
                                || act.type() == ActionType.RAISE || act.type() == ActionType.ALL_IN)) {
                            learnerRaisedPreflop = true;
                        }
                    } else {
                        act = learner.decideAndRecord(view, trajectory);
                        if (!trajectory.isEmpty()) {
                            actionCounts[trajectory.get(trajectory.size() - 1).actionBucket()]++;
                        }
                    }
                    applySafe(trainEngine, activeId, view, act);
                } else {
                    PokerBot opp = opponents.get(activeId);
                    applySafe(trainEngine, activeId, view, opp.decide(view));
                }
            }
            trainEngine.drainEvents();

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
                        : net.trainActorCriticBatch(batch, curLr, curEnt, refAnchor, 0.12f);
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
                EvalStats eval = evaluateDuplicate(net, tableSize, evalPairs);
                if (h >= warmupHands && eval.bb100 >= bestBb100) {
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

        EvalStats bestEval = evaluateDuplicate(bestNet, tableSize, evalPairs);
        if (bestEval.bb100 > bestBb100) {
            bestBb100 = bestEval.bb100;
        }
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

    private static EvalStats evaluateDuplicate(ActorCriticNetwork net, int tableSize, int seedPairs) {
        long netChips = 0;
        int handsPlayed = 0;
        int handsWon = 0;
        int vpipCount = 0;
        int pfrCount = 0;

        for (int s = 0; s < seedPairs; s++) {
            long handSeed = 777_000L + s * 31L;
            for (int rot = 0; rot < 2; rot++) {
                int nnSeat = rot == 0 ? 0 : (tableSize / 2);
                TableEngine engine = new TableEngine(TableConfig.cashGame("nn-eval", tableSize, SB, BB, STACK));
                Map<String, PokerBot> bots = new HashMap<>();

                for (int seat = 0; seat < tableSize; seat++) {
                    if (seat == nnSeat) {
                        bots.put("nn", new NeuralPokerBot("nn", "EvalNN", net, 0.60f, 120, handSeed + seat));
                        engine.seatPlayer(seat, "nn", "EvalNN", STACK, true);
                    } else {
                        String oid = "eval-opp-" + seat;
                        PokerBot opp = (seat % 2 == 1)
                                ? new GtoMathBot(oid, "EvalGTO", handSeed + seat)
                                : new RuleBasedBot(oid, "EvalBAL", RuleBasedBot.Profile.BALANCED, handSeed + seat);
                        bots.put(oid, opp);
                        engine.seatPlayer(seat, oid, opp.name(), STACK, true);
                    }
                }
                engine.drainEvents();

                long pre = getStack(engine, "nn");
                engine.startHand(handSeed);
                handsPlayed++;

                int guard = 0;
                while (engine.phase().isBettingPhase() && guard++ < 400) {
                    String activeId = engine.activePlayerId();
                    if (activeId == null) break;
                    PlayerView view = engine.getPlayerView(activeId);
                    applySafe(engine, activeId, view, bots.get(activeId).decide(view));
                }

                boolean didVpip = false;
                boolean didPfr = false;
                for (GameEvent ev : engine.drainEvents()) {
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

    private static PokerBot createStage1Opponent(String oppType, String oppId, int seat, long seed) {
        String key = (oppType == null || oppType.isBlank()) ? "MIXED_PRO" : oppType.toUpperCase();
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