package io.pokerplatform.nn;

import io.pokerplatform.bots.HandEventObserver;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.nn.ModelEvaluator.EvalStats;
import io.pokerplatform.nn.NeuralTrainer.OpponentFactory;
import io.pokerplatform.nn.TrainingModels.OptimizerOptions;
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
 * Executes Stage 1 (heuristic/league opponents + optional imitation warmup) and Stage 2 (self-play snapshot pool).
 */
final class OnlineRlTrainer {
    private OnlineRlTrainer() {
    }

    static int run(
            ActorCriticNetwork net,
            ActorCriticNetwork initialRefAnchor,
            TrainingConfig cfg,
            OptimizerOptions opts,
            int[] featureIndexMap,
            boolean netUsesHud,
            int effectiveTrainMc,
            int tableSize,
            long sb,
            long bb,
            long stack,
            int sessionLength,
            int s1Hands,
            int s2Hands,
            int evalInterval,
            OpponentFactory oppFactory,
            ActorCriticNetwork v2TrapperAnchor,
            ModelEvaluator evaluator,
            TrainingProgressTracker tracker,
            Random rng,
            AtomicBoolean stopFlag,
            Consumer<TrainingProgress> onProgress
    ) {
        int totalHands = s1Hands + s2Hands;
        double warmupRatio = Math.max(0.0, Math.min(1.0, cfg.warmupRatio()));
        int warmupHands = (cfg.imitationWarmup() && s1Hands > 0)
                ? Math.max(1, (int) Math.round(s1Hands * warmupRatio))
                : 0;
        float warmupTemp = NeuralTrainer.clampFloat((float) cfg.warmupTemp(), 0.1f, 2.0f);
        float tempStart = NeuralTrainer.clampFloat((float) cfg.tempStart(), 0.1f, 2.0f);
        float tempEnd = NeuralTrainer.clampFloat((float) cfg.tempEnd(), 0.1f, 2.0f);
        float selfPlayTemp = NeuralTrainer.clampFloat((float) cfg.selfPlayTemp(), 0.1f, 2.0f);
        double snapshotProb = Math.max(0.0, Math.min(1.0, cfg.selfPlaySnapshotProb()));
        int poolSize = Math.max(1, Math.min(30, cfg.selfPlayPoolSize()));
        int snapshotInterval = cfg.selfPlaySnapshotInterval() > 0
                ? Math.max(50, cfg.selfPlaySnapshotInterval())
                : Math.max(200, s2Hands / Math.max(1, poolSize));

        ActorCriticNetwork refAnchor = initialRefAnchor;
        List<ActorCriticNetwork.TrainingStep> batch = new ArrayList<>();
        List<ActorCriticNetwork> selfPlayPool = new ArrayList<>();

        TableEngine trainEngine = null;
        Map<String, PokerBot> opponents = new HashMap<>();
        OpponentTracker trainTracker = new OpponentTracker();
        int sessionIdx = 0;
        int completed = 0;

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
                    PokerBot oppBot = selectSeatOpponent(
                            isStage1, cfg, oppFactory, oppId, sessionIdx, seat,
                            v2TrapperAnchor, selfPlayPool, snapshotProb, selfPlayTemp, effectiveTrainMc, rng
                    );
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

            long preStack = ModelEvaluator.getStack(trainEngine, "nn-learner");
            float progressRatio = (float) h / totalHands;
            float temp = NeuralTrainer.clampFloat(
                    isWarmup ? warmupTemp : (tempStart + (tempEnd - tempStart) * progressRatio),
                    0.1f, 2.5f
            );

            PokerBot teacher = isWarmup
                    ? OpponentResolver.createWarmupTeacher(cfg, oppFactory, rng.nextLong())
                    : null;

            List<NeuralPokerBot.DecisionStep> trajectory = playTrainingHand(
                    trainEngine, net, opponents, trainTracker, teacher,
                    featureIndexMap, netUsesHud, effectiveTrainMc, isWarmup, temp, tracker, rng
            );

            List<GameEvent> events = trainEngine.drainEvents();
            if (netUsesHud) {
                trainTracker.observeHandEvents(bb, events);
            }
            for (PokerBot opp : opponents.values()) {
                if (opp instanceof HandEventObserver observer) {
                    observer.observeHandEvents(bb, events);
                }
            }

            long postStack = ModelEvaluator.getStack(trainEngine, "nn-learner");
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
                tracker.recordLosses(lm);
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
                    selfPlayPool.remove(0);
                }
            }

            completed = h;

            if ((warmupHands > 0 && h == warmupHands) || h == s1Hands || h == totalHands || h % evalInterval == 0) {
                EvalStats eval = evaluator.evaluate(net);
                tracker.maybeUpdateBest(net, eval, h >= warmupHands);
                if (h == s1Hands) {
                    tracker.setStage1Bb100(eval.bb100());
                }
                tracker.addCheckpoint(h, stageName, eval, false);
                onProgress.accept(tracker.snapshot(
                        "RUNNING", stageName, completed,
                        h >= s1Hands ? tracker.stage1Bb100() : eval.bb100(),
                        eval
                ));
            }
        }
        return completed;
    }

    private static PokerBot selectSeatOpponent(
            boolean isStage1,
            TrainingConfig cfg,
            OpponentFactory oppFactory,
            String oppId,
            int sessionIdx,
            int seat,
            ActorCriticNetwork v2TrapperAnchor,
            List<ActorCriticNetwork> selfPlayPool,
            double snapshotProb,
            float selfPlayTemp,
            int effectiveTrainMc,
            Random rng
    ) {
        if (!isStage1 && !selfPlayPool.isEmpty() && rng.nextDouble() < snapshotProb) {
            ActorCriticNetwork snap = selfPlayPool.get(rng.nextInt(selfPlayPool.size()));
            return new NeuralPokerBot(oppId, "Snap-" + seat, snap, selfPlayTemp, effectiveTrainMc, rng.nextLong());
        }
        return OpponentResolver.createTrainingOpponent(cfg, oppFactory, oppId, sessionIdx, seat, v2TrapperAnchor, rng);
    }

    private static List<NeuralPokerBot.DecisionStep> playTrainingHand(
            TableEngine engine,
            ActorCriticNetwork net,
            Map<String, PokerBot> opponents,
            OpponentTracker trainTracker,
            PokerBot teacher,
            int[] featureIndexMap,
            boolean netUsesHud,
            int effectiveTrainMc,
            boolean isWarmup,
            float temp,
            TrainingProgressTracker tracker,
            Random rng
    ) {
        List<NeuralPokerBot.DecisionStep> trajectory = new ArrayList<>();
        boolean learnerRaisedPreflop = false;
        engine.startHand(rng.nextLong());

        int guard = 0;
        while (engine.phase().isBettingPhase() && guard++ < 400) {
            String activeId = engine.activePlayerId();
            if (activeId == null) break;
            PlayerView view = engine.getPlayerView(activeId);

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
                tracker.recordAction(bucket);

                PlayerAction act = FeatureExtractor.toPlayerAction("nn-learner", bucket, view);
                if (view.phase() == GamePhase.PRE_FLOP && (act.type() == ActionType.BET
                        || act.type() == ActionType.RAISE || act.type() == ActionType.ALL_IN)) {
                    learnerRaisedPreflop = true;
                }
                ModelEvaluator.applySafe(engine, activeId, view, act);
            } else {
                PokerBot opp = opponents.get(activeId);
                ModelEvaluator.applySafe(engine, activeId, view, opp.decide(view));
            }
        }
        return trajectory;
    }
}