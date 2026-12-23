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
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.EvalCheckpoint;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;
import io.pokerplatform.nn.TrainingModels.OptimizerOptions;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Fully configurable Actor-Critic neural network trainer supporting:
 * - Online RL (Stage 1 vs customizable individual bots/leagues + Stage 2 self-play pool)
 * - Offline dataset training (Supervised Behavioral Cloning or Offline Actor-Critic)
 * - Hybrid mode (Offline Pretrain → Online RL fine-tuning)
 * - Fine-tuning from an existing saved model checkpoint
 * - Configurable feature subsets, optimizer hyperparameters, temperature schedules, and evaluation gating
 */
public final class NeuralTrainer {
    @FunctionalInterface
    public interface OpponentFactory {
        PokerBot create(OpponentSpec spec, String playerId, long seed);
    }

    public record TrainingContext(
            ActorCriticNetwork baseModel,
            List<DatasetSample> datasetSamples,
            OpponentFactory opponentFactory
    ) {
        public static TrainingContext empty() {
            return new TrainingContext(null, List.of(), NeuralTrainer::defaultCreateOpponent);
        }
    }

    private NeuralTrainer() {
    }

    public static ActorCriticNetwork train(
            TrainingConfig cfg,
            AtomicBoolean stopFlag,
            Consumer<TrainingProgress> onProgress
    ) {
        return train(cfg, TrainingContext.empty(), stopFlag, onProgress);
    }

    public static ActorCriticNetwork train(
            TrainingConfig cfg,
            TrainingContext context,
            AtomicBoolean stopFlag,
            Consumer<TrainingProgress> onProgress
    ) {
        TrainingContext ctx = context != null ? context : TrainingContext.empty();
        OpponentFactory oppFactory = ctx.opponentFactory() != null ? ctx.opponentFactory() : NeuralTrainer::defaultCreateOpponent;
        List<DatasetSample> datasetSamples = ctx.datasetSamples() != null ? ctx.datasetSamples() : List.of();

        int tableSize = Math.max(2, Math.min(9, cfg.tableSize()));
        long sb = Math.max(1L, cfg.smallBlind());
        long bb = Math.max(sb, cfg.bigBlind());
        long stack = Math.max(bb * 2L, cfg.startingStack());
        int sessionLength = Math.max(10, cfg.sessionLength());
        int trainMcTrials = Math.max(0, Math.min(500, cfg.trainMcTrials()));

        String mode = normalizeMode(cfg.trainingMode());
        boolean runOffline = "OFFLINE_ONLY".equals(mode)
                || "OFFLINE_PRETRAIN_THEN_RL".equals(mode);
        boolean runOnline = !"OFFLINE_ONLY".equals(mode);

        if (runOffline && datasetSamples.isEmpty()) {
            throw new IllegalArgumentException(
                    "Offline/Hybrid training requires at least one matching dataset sample." +
                    " Adjust filters or record a simulation first."
            );
        }

        int s1Hands = runOnline ? Math.max(0, cfg.stage1Hands()) : 0;
        int s2Hands = runOnline ? Math.max(0, cfg.stage2Hands()) : 0;
        if (runOnline && s1Hands + s2Hands <= 0) {
            throw new IllegalArgumentException("Online RL requires Stage 1 hands + Stage 2 hands > 0.");
        }
        int totalHands = s1Hands + s2Hands;
        int offlineEpochsPlanned = runOffline ? Math.max(1, cfg.datasetEpochs()) : 0;
        int evalInterval = Math.max(50, cfg.evalInterval());
        int evalHandsTarget = Math.max(40, cfg.evalHands());
        int evalBlockLen = Math.max(10, Math.min(evalHandsTarget, cfg.evalBlockLength()));
        float evalTemp = clampFloat((float) cfg.evalTemp(), 0.1f, 2.0f);
        int evalMcTrials = Math.max(0, Math.min(500, cfg.evalMcTrials()));

        double vpipMin = Math.max(0.0, Math.min(100.0, cfg.vpipMin()));
        double vpipMax = Math.max(vpipMin, Math.min(100.0, cfg.vpipMax()));

        long seed = cfg.seed() == 0 ? System.currentTimeMillis() : cfg.seed();
        Random rng = new Random(seed);
        OptimizerOptions opts = cfg.optimizerOptions();

        ActorCriticNetwork v2TrapperAnchor = tryLoadV2Model();

        // Build or clone network for fine-tuning
        ActorCriticNetwork net;
        boolean fineTuning = ctx.baseModel() != null;
        if (fineTuning) {
            net = ctx.baseModel().copySnapshot();
        } else {
            List<String> modelFeatures = FeatureExtractor.resolveFeatures(cfg.featureGroups());
            int h1 = Math.max(8, Math.min(1024, cfg.hidden1()));
            int h2 = Math.max(8, Math.min(1024, cfg.hidden2()));
            net = new ActorCriticNetwork(
                    modelFeatures, h1, h2, FeatureExtractor.ACTION_COUNT,
                    cfg.allowDeepAllIn(), seed
            );
        }
        int[] featureIndexMap = FeatureExtractor.buildIndexMap(net.featureNames);
        boolean netUsesMc = net.featureNames.stream().anyMatch(n -> n.startsWith("mc."));
        boolean netUsesHud = net.featureNames.stream().anyMatch(n -> n.startsWith("opp."));
        int effectiveTrainMc = netUsesMc ? trainMcTrials : 0;
        int effectiveEvalMc = netUsesMc ? evalMcTrials : 0;

        List<EvalCheckpoint> checkpoints = new ArrayList<>();
        long[] actionCounts = new long[FeatureExtractor.ACTION_COUNT];

        long startNs = System.nanoTime();
        double stage1Bb100 = 0.0;
        double bestBb100 = -99999.0;
        ActorCriticNetwork bestNet = net.copySnapshot();
        ActorCriticNetwork refAnchor = (fineTuning && opts.useKlAnchor()) ? net.copySnapshot() : null;
        double lastPolicyLoss = 0.0;
        double lastValueLoss = 0.0;
        double lastEntropy = 1.5;
        int offlineEpochsCompleted = 0;

        EvalStats baseline = evaluate(net, tableSize, sb, bb, stack, evalHandsTarget, evalBlockLen,
                evalTemp, effectiveEvalMc, cfg.evalOpponents(), oppFactory, v2TrapperAnchor);
        double baselineBb100 = baseline.bb100;
        checkpoints.add(new EvalCheckpoint(
                0, "BASELINE", round2(baseline.bb100), round2(baseline.winPct),
                0, 0, 1.6, round2(baseline.vpipPct), round2(baseline.pfrPct)
        ));

        String summaryNote = buildSummaryNote(mode, cfg, net, fineTuning, datasetSamples.size());
        onProgress.accept(buildProgress(
                "RUNNING", runOffline ? "OFFLINE_PRETRAIN" : "STAGE_1_VS_HEURISTIC", cfg.modelName(),
                0, totalHands, startNs, baselineBb100, baselineBb100,
                baseline, 0, 0, 1.6, actionCounts, checkpoints, null,
                datasetSamples.size(), 0, offlineEpochsPlanned, summaryNote
        ));

        // ---------------------------------------------------------------------
        // Optional Offline Dataset Training Phase (BC or Offline Actor-Critic)
        // ---------------------------------------------------------------------
        if (runOffline) {
            boolean offlineSupervised = !"OFFLINE_AC".equalsIgnoreCase(cfg.offlineAlgorithm());
            int batchSize = Math.max(8, Math.min(2048, cfg.datasetBatchSize()));
            float offlineLr = (float) Math.max(1e-6, cfg.datasetLearningRate());
            float offlineEnt = (float) Math.max(0.0, cfg.entropyCoef());

            List<DatasetSample> shuffled = new ArrayList<>(datasetSamples);
            for (int epoch = 1; epoch <= offlineEpochsPlanned; epoch++) {
                if (stopFlag.get()) break;
                Collections.shuffle(shuffled, rng);

                List<ActorCriticNetwork.TrainingStep> batch = new ArrayList<>(batchSize);
                for (DatasetSample sample : shuffled) {
                    if (stopFlag.get()) break;
                    float[] proj = FeatureExtractor.project(sample.features(), featureIndexMap);
                    boolean[] mask = sample.mask() != null && sample.mask().length == FeatureExtractor.ACTION_COUNT
                            ? sample.mask().clone()
                            : new boolean[]{false, true, false, false, false, false};
                    int bucket = Math.max(0, Math.min(FeatureExtractor.ACTION_COUNT - 1, sample.actionBucket()));
                    if (!mask[bucket]) mask[bucket] = true;

                    var fp = net.forward(proj, mask, 1.0f);
                    float reward = Math.max(-opts.rewardClip(), Math.min(opts.rewardClip(), sample.rewardReturn()));
                    batch.add(new ActorCriticNetwork.TrainingStep(fp, bucket, reward));
                    actionCounts[bucket]++;

                    if (batch.size() >= batchSize) {
                        var lm = offlineSupervised
                                ? net.trainSupervisedBatch(batch, offlineLr, offlineEnt, opts)
                                : net.trainActorCriticBatch(batch, offlineLr, offlineEnt, refAnchor,
                                opts.useKlAnchor() ? opts.klCoef() : 0f, opts);
                        lastPolicyLoss = lm.policyLoss();
                        lastValueLoss = lm.valueLoss();
                        lastEntropy = lm.entropy();
                        batch.clear();
                    }
                }
                if (!batch.isEmpty()) {
                    var lm = offlineSupervised
                            ? net.trainSupervisedBatch(batch, offlineLr, offlineEnt, opts)
                            : net.trainActorCriticBatch(batch, offlineLr, offlineEnt, refAnchor,
                            opts.useKlAnchor() ? opts.klCoef() : 0f, opts);
                    lastPolicyLoss = lm.policyLoss();
                    lastValueLoss = lm.valueLoss();
                    lastEntropy = lm.entropy();
                }

                offlineEpochsCompleted = epoch;
                EvalStats eval = evaluate(net, tableSize, sb, bb, stack, evalHandsTarget, evalBlockLen,
                        evalTemp, effectiveEvalMc, cfg.evalOpponents(), oppFactory, v2TrapperAnchor);
                boolean healthy = !cfg.gateByVpip() || (eval.vpipPct >= vpipMin && eval.vpipPct <= vpipMax);
                if (healthy && eval.bb100 >= bestBb100) {
                    bestBb100 = eval.bb100;
                    bestNet = net.copySnapshot();
                }
                if (!runOnline && epoch == offlineEpochsPlanned) {
                    stage1Bb100 = eval.bb100;
                }
                checkpoints.add(new EvalCheckpoint(
                        -epoch, "OFFLINE_PRETRAIN", round2(eval.bb100), round2(eval.winPct),
                        round4(lastPolicyLoss), round4(lastValueLoss), round4(lastEntropy),
                        round2(eval.vpipPct), round2(eval.pfrPct)
                ));
                onProgress.accept(buildProgress(
                        "RUNNING", "OFFLINE_PRETRAIN", cfg.modelName(),
                        0, totalHands, startNs, baselineBb100, eval.bb100,
                        eval, lastPolicyLoss, lastValueLoss, lastEntropy,
                        actionCounts, checkpoints, null,
                        datasetSamples.size(), offlineEpochsCompleted, offlineEpochsPlanned, summaryNote
                ));
            }

            if (opts.useKlAnchor()) {
                refAnchor = net.copySnapshot();
            }
        }

        // ---------------------------------------------------------------------
        // Online RL Phase (Stage 1 vs Custom Bots/League + Stage 2 Self-Play)
        // ---------------------------------------------------------------------
        int completed = 0;
        if (runOnline && !stopFlag.get()) {
            double warmupRatio = Math.max(0.0, Math.min(1.0, cfg.warmupRatio()));
            int warmupHands = (cfg.imitationWarmup() && s1Hands > 0)
                    ? Math.max(1, (int) Math.round(s1Hands * warmupRatio))
                    : 0;
            float warmupTemp = clampFloat((float) cfg.warmupTemp(), 0.1f, 2.0f);
            float tempStart = clampFloat((float) cfg.tempStart(), 0.1f, 2.0f);
            float tempEnd = clampFloat((float) cfg.tempEnd(), 0.1f, 2.0f);
            float selfPlayTemp = clampFloat((float) cfg.selfPlayTemp(), 0.1f, 2.0f);
            double snapshotProb = Math.max(0.0, Math.min(1.0, cfg.selfPlaySnapshotProb()));
            int poolSize = Math.max(1, Math.min(30, cfg.selfPlayPoolSize()));
            int snapshotInterval = cfg.selfPlaySnapshotInterval() > 0
                    ? Math.max(50, cfg.selfPlaySnapshotInterval())
                    : Math.max(200, s2Hands / Math.max(1, poolSize));

            List<ActorCriticNetwork.TrainingStep> batch = new ArrayList<>();
            List<ActorCriticNetwork> selfPlayPool = new ArrayList<>();

            TableEngine trainEngine = null;
            Map<String, PokerBot> opponents = new HashMap<>();
            OpponentTracker trainTracker = new OpponentTracker();
            int sessionIdx = 0;

            for (int h = 1; h <= totalHands; h++) {
                if (stopFlag.get()) break;

                boolean isStage1 = h <= s1Hands;
                String stageName = isStage1 ? "STAGE_1_VS_HEURISTIC" : "STAGE_2_SELF_PLAY";
                boolean isWarmup = isStage1 && h <= warmupHands;

                if (trainEngine == null || (h - 1) % sessionLength == 0 || (s1Hands > 0 && h == s1Hands + 1)) {
                    sessionIdx++;
                    trainTracker.reset();
                    trainEngine = new TableEngine(TableConfig.cashGame("nn-train", tableSize, sb, bb, stack));
                    opponents.clear();
                    trainEngine.seatPlayer(0, "nn-learner", cfg.modelName(), stack, true);

                    for (int seat = 1; seat < tableSize; seat++) {
                        String oppId = "opp-" + sessionIdx + "-" + seat;
                        PokerBot oppBot;
                        if (isStage1) {
                            oppBot = createTrainingOpponent(cfg, oppFactory, oppId, sessionIdx, seat, v2TrapperAnchor, rng);
                        } else {
                            boolean useSnapshot = !selfPlayPool.isEmpty() && rng.nextDouble() < snapshotProb;
                            if (useSnapshot) {
                                ActorCriticNetwork snap = selfPlayPool.get(rng.nextInt(selfPlayPool.size()));
                                oppBot = new NeuralPokerBot(oppId, "Snap-" + seat, snap, selfPlayTemp, effectiveTrainMc, rng.nextLong());
                            } else {
                                oppBot = createTrainingOpponent(cfg, oppFactory, oppId, sessionIdx, seat, v2TrapperAnchor, rng);
                            }
                        }
                        opponents.put(oppId, oppBot);
                        trainEngine.seatPlayer(seat, oppId, oppBot.name(), stack, true);
                    }
                    trainEngine.drainEvents();
                }

                for (var seat : trainEngine.getSnapshot().seats()) {
                    if (seat.stack() < stack / 2) {
                        trainEngine.rebuy(seat.playerId(), stack - seat.stack());
                    }
                }

                long preStack = getStack(trainEngine, "nn-learner");
                float progressRatio = (float) h / totalHands;
                float temp = isWarmup ? warmupTemp : (tempStart + (tempEnd - tempStart) * progressRatio);
                temp = clampFloat(temp, 0.1f, 2.5f);

                PokerBot teacher = isWarmup ? createWarmupTeacher(cfg, oppFactory, rng.nextLong()) : null;

                List<NeuralPokerBot.DecisionStep> trajectory = new ArrayList<>();
                boolean learnerRaisedPreflop = false;
                trainEngine.startHand(rng.nextLong());

                int guard = 0;
                while (trainEngine.phase().isBettingPhase() && guard++ < 400) {
                    String activeId = trainEngine.activePlayerId();
                    if (activeId == null) break;
                    PlayerView view = trainEngine.getPlayerView(activeId);

                    if ("nn-learner".equals(activeId)) {
                        OpponentTracker.OpponentSummary oppSummary = netUsesHud
                                ? trainTracker.snapshotFor(view, "nn-learner")
                                : OpponentTracker.OpponentSummary.NEUTRAL;
                        float[] allFeats = FeatureExtractor.extract(view, learnerRaisedPreflop, effectiveTrainMc, oppSummary);
                        float[] feats = FeatureExtractor.project(allFeats, featureIndexMap);
                        boolean[] mask = FeatureExtractor.legalActionMask(view, net.allowDeepAllIn);
                        var fp = net.forward(feats, mask, temp);

                        int bucket;
                        if (isWarmup && teacher != null) {
                            PlayerAction teacherAct = teacher.decide(view);
                            bucket = FeatureExtractor.mapActionToBucket(teacherAct, view);
                            if (!mask[bucket]) bucket = mask[1] ? 1 : (mask[2] ? 2 : 0);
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
                if (netUsesHud) {
                    trainTracker.observeHandEvents(bb, events);
                }
                for (PokerBot opp : opponents.values()) {
                    if (opp instanceof NeuralPokerBot nb) {
                        nb.observeHandEvents(bb, events);
                    }
                }

                long postStack = getStack(trainEngine, "nn-learner");
                float scaledReward = Math.max(-opts.rewardClip(),
                        Math.min(opts.rewardClip(), (float) ((postStack - preStack) / (opts.rewardScaleBb() * bb))));

                for (var step : trajectory) {
                    batch.add(new ActorCriticNetwork.TrainingStep(step.forward(), step.actionBucket(), scaledReward));
                }

                int batchHandsLimit = isWarmup ? opts.warmupBatchHands() : opts.onlineBatchHands();
                if (h % batchHandsLimit == 0 && !batch.isEmpty()) {
                    float curLr = (float) (cfg.learningRate() * Math.max(0.05, 1.0 - opts.lrDecayFactor() * progressRatio));
                    float curEnt = (float) Math.max(0.0, cfg.entropyCoef());
                    ActorCriticNetwork.LossMetrics lm = isWarmup
                            ? net.trainSupervisedBatch(batch, curLr, opts.warmupEntropyCoef(), opts)
                            : net.trainActorCriticBatch(batch, curLr, curEnt, refAnchor,
                            opts.useKlAnchor() ? opts.klCoef() : 0f, opts);
                    lastPolicyLoss = lm.policyLoss();
                    lastValueLoss = lm.valueLoss();
                    lastEntropy = lm.entropy();
                    batch.clear();
                }

                if (warmupHands > 0 && h == warmupHands && opts.useKlAnchor()) {
                    refAnchor = net.copySnapshot();
                }

                if (h == s1Hands) {
                    selfPlayPool.add(net.copySnapshot());
                } else if (!isStage1 && s2Hands > 0 && (h - s1Hands) % snapshotInterval == 0) {
                    selfPlayPool.add(net.copySnapshot());
                    while (selfPlayPool.size() > poolSize) {
                        selfPlayPool.removeFirst();
                    }
                }

                completed = h;

                if ((warmupHands > 0 && h == warmupHands) || h == s1Hands || h == totalHands || h % evalInterval == 0) {
                    EvalStats eval = evaluate(net, tableSize, sb, bb, stack, evalHandsTarget, evalBlockLen,
                            evalTemp, effectiveEvalMc, cfg.evalOpponents(), oppFactory, v2TrapperAnchor);
                    boolean healthyVpip = !cfg.gateByVpip() || (eval.vpipPct >= vpipMin && eval.vpipPct <= vpipMax);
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
                            actionCounts, checkpoints, null,
                            datasetSamples.size(), offlineEpochsCompleted, offlineEpochsPlanned, summaryNote
                    ));
                }
            }
        }

        if (bestBb100 < -90000.0) {
            bestNet = net.copySnapshot();
        }
        EvalStats bestEval = evaluate(bestNet, tableSize, sb, bb, stack, evalHandsTarget, evalBlockLen,
                evalTemp, effectiveEvalMc, cfg.evalOpponents(), oppFactory, v2TrapperAnchor);
        BotRegistry.setNeuralNetwork(bestNet);

        String finalStatus = stopFlag.get() ? "STOPPED" : "COMPLETED";
        onProgress.accept(buildProgress(
                finalStatus, "DONE", cfg.modelName(),
                completed, totalHands, startNs, baselineBb100,
                stage1Bb100 == 0.0 ? bestEval.bb100 : stage1Bb100,
                bestEval, lastPolicyLoss, lastValueLoss, lastEntropy,
                actionCounts, checkpoints, null,
                datasetSamples.size(), offlineEpochsCompleted, offlineEpochsPlanned, summaryNote
        ));
        return bestNet;
    }

    private record EvalStats(double bb100, double winPct, double vpipPct, double pfrPct) {
    }

    private static EvalStats evaluate(
            ActorCriticNetwork net,
            int tableSize,
            long sb,
            long bb,
            long stack,
            int targetHands,
            int blockLen,
            float evalTemp,
            int evalMcTrials,
            List<OpponentSpec> customEvalOpponents,
            OpponentFactory oppFactory,
            ActorCriticNetwork v2TrapperAnchor
    ) {
        long netChips = 0;
        int handsPlayed = 0;
        int handsWon = 0;
        int vpipCount = 0;
        int pfrCount = 0;

        int safeBlock = Math.max(10, blockLen);
        int blocks = Math.max(2, (int) Math.ceil((double) targetHands / safeBlock));
        boolean useCustomEval = customEvalOpponents != null && !customEvalOpponents.isEmpty();
        Random evalRng = new Random(888_123L);

        for (int b = 0; b < blocks; b++) {
            boolean includeV2 = (b % 2 == 1);
            int nnSeat = (b / 2) % tableSize;

            TableEngine engine = new TableEngine(TableConfig.cashGame("nn-eval", tableSize, sb, bb, stack));
            NeuralPokerBot nnBot = new NeuralPokerBot("nn", "EvalNN", net, evalTemp, evalMcTrials, 888_000L + b);
            Map<String, PokerBot> bots = new HashMap<>();
            bots.put("nn", nnBot);

            for (int seat = 0; seat < tableSize; seat++) {
                if (seat == nnSeat) {
                    engine.seatPlayer(seat, "nn", "EvalNN", stack, true);
                } else {
                    String oid = "eval-opp-" + b + "-" + seat;
                    long s = 900_000L + b * 31L + seat;
                    PokerBot opp;
                    if (useCustomEval) {
                        OpponentSpec chosen = pickWeightedOpponent(customEvalOpponents, evalRng);
                        opp = oppFactory.create(chosen, oid, s);
                    } else if (includeV2 && seat == (nnSeat + 1) % tableSize) {
                        opp = (v2TrapperAnchor != null)
                                ? new NeuralPokerBot(oid, "EvalV2", v2TrapperAnchor, 0.25f, 0, s)
                                : ArchetypeBots.limpTrapper(oid, "EvalTrapper", s);
                    } else {
                        opp = (seat % 2 == 1)
                                ? new GtoMathBot(oid, "EvalGTO", s)
                                : new RuleBasedBot(oid, "EvalBAL", RuleBasedBot.Profile.BALANCED, s);
                    }
                    bots.put(oid, opp);
                    engine.seatPlayer(seat, oid, opp.name(), stack, true);
                }
            }
            engine.drainEvents();

            for (int h = 0; h < safeBlock; h++) {
                for (var seat : engine.getSnapshot().seats()) {
                    if (seat.stack() < stack / 2) {
                        engine.rebuy(seat.playerId(), stack - seat.stack());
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
                nnBot.observeHandEvents(bb, events);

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

        double bb100 = handsPlayed == 0 ? 0.0 : ((double) netChips / bb) * (100.0 / handsPlayed);
        double winPct = handsPlayed == 0 ? 0.0 : (handsWon * 100.0) / handsPlayed;
        double vpipPct = handsPlayed == 0 ? 0.0 : (vpipCount * 100.0) / handsPlayed;
        double pfrPct = handsPlayed == 0 ? 0.0 : (pfrCount * 100.0) / handsPlayed;
        return new EvalStats(bb100, winPct, vpipPct, pfrPct);
    }

    private static PokerBot createTrainingOpponent(
            TrainingConfig cfg,
            OpponentFactory oppFactory,
            String oppId,
            int sessionIdx,
            int seat,
            ActorCriticNetwork v2TrapperAnchor,
            Random rng
    ) {
        if (cfg.selectedOpponents() != null && !cfg.selectedOpponents().isEmpty()) {
            OpponentSpec chosen = pickWeightedOpponent(cfg.selectedOpponents(), rng);
            return oppFactory.create(chosen, oppId, rng.nextLong());
        }
        return createLeagueOpponent(cfg.stage1Opponent(), oppId, sessionIdx, seat, v2TrapperAnchor, rng.nextLong());
    }

    private static PokerBot createWarmupTeacher(TrainingConfig cfg, OpponentFactory oppFactory, long seed) {
        if (cfg.warmupTeacher() != null) {
            return oppFactory.create(cfg.warmupTeacher(), "nn-learner", seed);
        }
        return new GtoMathBot("nn-learner", "GtoTeacher", seed);
    }

    public static OpponentSpec pickWeightedOpponent(List<OpponentSpec> specs, Random rng) {
        double total = 0.0;
        for (OpponentSpec s : specs) total += Math.max(0.1, s.weight());
        double r = rng.nextDouble() * total;
        double acc = 0.0;
        for (OpponentSpec s : specs) {
            acc += Math.max(0.1, s.weight());
            if (r <= acc) return s;
        }
        return specs.getLast();
    }

    public static PokerBot defaultCreateOpponent(OpponentSpec spec, String playerId, long seed) {
        String source = spec.source();
        String type = spec.type();
        if ("ARCHETYPE".equals(source)) {
            return switch (type) {
                case "CALLING_STATION" -> ArchetypeBots.callingStation(playerId, spec.name(), seed);
                case "NIT" -> ArchetypeBots.nit(playerId, spec.name(), seed);
                case "MANIAC" -> ArchetypeBots.maniac(playerId, spec.name(), seed);
                case "LIMP_TRAPPER" -> ArchetypeBots.limpTrapper(playerId, spec.name(), seed);
                default -> BotRegistry.create("BALANCED", playerId, spec.name(), seed);
            };
        }
        if ("MODEL".equals(source) && spec.modelFile() != null && !spec.modelFile().isBlank()) {
            try {
                Path p = Path.of("models", spec.modelFile());
                if (Files.isRegularFile(p)) {
                    ActorCriticNetwork net = ActorCriticNetwork.load(p);
                    float temp = net.inputDim >= 46 ? 0.45f : 0.25f;
                    return new NeuralPokerBot(playerId, spec.name(), net, temp, seed);
                }
            } catch (Exception ignored) {
            }
        }
        return BotRegistry.create(type, playerId, spec.name(), seed);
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
        switch (key) {
            case "ADAPTIVE_LEAGUE" -> {
                int theme = sessionIdx % 4;
                return switch (theme) {
                    case 0, 1 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                    case 2 -> (seat == 1 || seat == 3)
                            ? ((v2TrapperAnchor != null)
                            ? new NeuralPokerBot(oppId, "Opp-V2", v2TrapperAnchor, 0.25f, 0, seed)
                            : ArchetypeBots.limpTrapper(oppId, "Opp-Trapper", seed))
                            : new GtoMathBot(oppId, "Opp-GTO", seed);
                    default -> switch (seat % 4) {
                        case 0 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                        case 1 -> ArchetypeBots.callingStation(oppId, "Opp-Station", seed);
                        case 2 -> ArchetypeBots.nit(oppId, "Opp-Nit", seed);
                        default -> ArchetypeBots.maniac(oppId, "Opp-Maniac", seed);
                    };
                };
            }
            case "MIXED_PRO" -> {
                return switch (seat % 4) {
                    case 0, 1 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                    case 2 -> new RuleBasedBot(oppId, "Opp-LAG", RuleBasedBot.Profile.LAG, seed);
                    default -> new RuleBasedBot(oppId, "Opp-TAG", RuleBasedBot.Profile.TAG, seed);
                };
            }
            case "MIXED" -> {
                return switch (seat % 3) {
                    case 0 -> new RuleBasedBot(oppId, "Opp-TAG", RuleBasedBot.Profile.TAG, seed);
                    case 1 -> new RuleBasedBot(oppId, "Opp-BAL", RuleBasedBot.Profile.BALANCED, seed);
                    default -> new RuleBasedBot(oppId, "Opp-LAG", RuleBasedBot.Profile.LAG, seed);
                };
            }
        }
        return switch (key) {
            case "CALLING_STATION" -> ArchetypeBots.callingStation(oppId, "Opp-Station", seed);
            case "NIT" -> ArchetypeBots.nit(oppId, "Opp-Nit", seed);
            case "MANIAC" -> ArchetypeBots.maniac(oppId, "Opp-Maniac", seed);
            case "LIMP_TRAPPER" -> ArchetypeBots.limpTrapper(oppId, "Opp-Trapper", seed);
            default -> BotRegistry.create(key, oppId, "Opp-" + key, seed);
        };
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

    private static String normalizeMode(String mode) {
        if (mode == null || mode.isBlank()) return "ONLINE_RL";
        String m = mode.trim().toUpperCase();
        return switch (m) {
            case "OFFLINE_ONLY", "OFFLINE_PRETRAIN_THEN_RL", "ONLINE_RL" -> m;
            default -> "ONLINE_RL";
        };
    }

    private static String buildSummaryNote(
            String mode, TrainingConfig cfg, ActorCriticNetwork net, boolean fineTuning, int sampleCount
    ) {
        String arch = (fineTuning ? "Fine-tune " : "Fresh ") + net.inputDim + "→" + net.hidden1 + "→" + net.hidden2;
        String opps = (cfg.selectedOpponents() != null && !cfg.selectedOpponents().isEmpty())
                ? cfg.selectedOpponents().size() + " custom bot(s)"
                : (cfg.stage1Opponent() == null ? "ADAPTIVE_LEAGUE" : cfg.stage1Opponent());
        String data = sampleCount > 0 ? (" · " + sampleCount + " log samples") : "";
        return mode + " · " + arch + " · " + opps + data;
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
            String error,
            int datasetSamplesUsed, int datasetEpochsCompleted, int datasetEpochsPlanned,
            String summaryNote
    ) {
        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = completed / (elapsedMs / 1000.0);
        double pct;
        if (total > 0) {
            pct = (completed * 100.0) / total;
        } else if (datasetEpochsPlanned > 0) {
            pct = (datasetEpochsCompleted * 100.0) / datasetEpochsPlanned;
        } else {
            pct = 100.0;
        }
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
                dist, List.copyOf(checkpoints), error,
                datasetSamplesUsed, datasetEpochsCompleted, datasetEpochsPlanned,
                summaryNote
        );
    }

    private static float clampFloat(float v, float min, float max) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return min;
        return Math.max(min, Math.min(max, v));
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
