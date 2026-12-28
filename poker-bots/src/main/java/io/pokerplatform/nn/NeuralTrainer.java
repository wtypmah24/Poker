package io.pokerplatform.nn;

import io.pokerplatform.bots.BotRegistry;
import java.util.Collections;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.nn.ModelEvaluator.EvalStats;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;
import io.pokerplatform.nn.TrainingModels.OptimizerOptions;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Orchestrates Actor-Critic neural network training across Offline (BC / Offline AC),
 * Online RL (Stage 1 league/custom opponents + Stage 2 self-play pool), and Hybrid pipelines.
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
            return new TrainingContext(null, Collections.emptyList(), NeuralTrainer::defaultCreateOpponent);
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
        List<DatasetSample> datasetSamples = ctx.datasetSamples() != null ? ctx.datasetSamples() : Collections.emptyList();

        int tableSize = Math.max(2, Math.min(9, cfg.tableSize()));
        long sb = Math.max(1L, cfg.smallBlind());
        long bb = Math.max(sb, cfg.bigBlind());
        long stack = Math.max(bb * 2L, cfg.startingStack());
        int sessionLength = Math.max(10, cfg.sessionLength());
        int trainMcTrials = Math.max(0, Math.min(500, cfg.trainMcTrials()));

        String mode = normalizeMode(cfg.trainingMode());
        boolean runOffline = "OFFLINE_ONLY".equals(mode) || "OFFLINE_PRETRAIN_THEN_RL".equals(mode);
        boolean runOnline = !"OFFLINE_ONLY".equals(mode);

        if (runOffline && datasetSamples.isEmpty()) {
            throw new IllegalArgumentException(
                    "Offline/Hybrid training requires at least one matching dataset sample. Adjust filters or record a simulation first."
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
        ActorCriticNetwork v2TrapperAnchor = OpponentResolver.tryLoadV2Model();

        boolean fineTuning = ctx.baseModel() != null;
        ActorCriticNetwork net = initializeNetwork(cfg, ctx.baseModel(), seed);
        int[] featureIndexMap = FeatureExtractor.buildIndexMap(net.featureNames);
        boolean netUsesMc = net.featureNames.stream().anyMatch(n -> n.startsWith("mc."));
        boolean netUsesHud = net.featureNames.stream().anyMatch(n -> n.startsWith("opp."));
        int effectiveTrainMc = netUsesMc ? trainMcTrials : 0;
        int effectiveEvalMc = netUsesMc ? evalMcTrials : 0;

        ModelEvaluator evaluator = new ModelEvaluator(
                tableSize, sb, bb, stack, evalHandsTarget, evalBlockLen,
                evalTemp, effectiveEvalMc, cfg.evalOpponents(), oppFactory, v2TrapperAnchor
        );

        long startNs = System.nanoTime();
        EvalStats baseline = evaluator.evaluate(net);
        String summaryNote = buildSummaryNote(mode, cfg, net, fineTuning, datasetSamples.size());
        TrainingProgressTracker tracker = new TrainingProgressTracker(
                cfg.modelName(), totalHands, datasetSamples.size(), offlineEpochsPlanned,
                summaryNote, startNs, baseline.bb100(), net, cfg.gateByVpip(), vpipMin, vpipMax
        );
        tracker.addCheckpoint(0, "BASELINE", baseline, false);
        onProgress.accept(tracker.snapshot(
                "RUNNING", runOffline ? "OFFLINE_PRETRAIN" : "STAGE_1_VS_HEURISTIC",
                0, baseline.bb100(), baseline
        ));

        ActorCriticNetwork refAnchor = (fineTuning && opts.useKlAnchor()) ? net.copySnapshot() : null;
        if (runOffline) {
            OfflineTrainer.run(
                    net, refAnchor, cfg, opts, datasetSamples, featureIndexMap,
                    offlineEpochsPlanned, runOnline, evaluator, tracker, rng, stopFlag, onProgress
            );
            if (opts.useKlAnchor()) {
                refAnchor = net.copySnapshot();
            }
        }

        int completed = 0;
        if (runOnline && !stopFlag.get()) {
            completed = OnlineRlTrainer.run(
                    net, refAnchor, cfg, opts, featureIndexMap, netUsesHud, effectiveTrainMc,
                    tableSize, sb, bb, stack, sessionLength, s1Hands, s2Hands, evalInterval,
                    oppFactory, v2TrapperAnchor, evaluator, tracker, rng, stopFlag, onProgress
            );
        }

        ActorCriticNetwork bestNet = tracker.selectBestOrFallback(net);
        EvalStats bestEval = evaluator.evaluate(bestNet);
        BotRegistry.setNeuralNetwork(bestNet);

        String finalStatus = stopFlag.get() ? "STOPPED" : "COMPLETED";
        double stage1OrBest = tracker.stage1Bb100() == 0.0 ? bestEval.bb100() : tracker.stage1Bb100();
        onProgress.accept(tracker.snapshot(finalStatus, "DONE", completed, stage1OrBest, bestEval));
        return bestNet;
    }

    public static OpponentSpec pickWeightedOpponent(List<OpponentSpec> specs, Random rng) {
        return OpponentResolver.pickWeighted(specs, rng);
    }

    public static PokerBot defaultCreateOpponent(OpponentSpec spec, String playerId, long seed) {
        return OpponentResolver.defaultCreateOpponent(spec, playerId, seed);
    }

    static float clampFloat(float v, float min, float max) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return min;
        return Math.max(min, Math.min(max, v));
    }

    private static ActorCriticNetwork initializeNetwork(TrainingConfig cfg, ActorCriticNetwork baseModel, long seed) {
        if (baseModel != null) {
            return baseModel.copySnapshot();
        }
        List<String> modelFeatures = FeatureExtractor.resolveFeatures(cfg.featureGroups());
        int h1 = Math.max(8, Math.min(1024, cfg.hidden1()));
        int h2 = Math.max(8, Math.min(1024, cfg.hidden2()));
        return new ActorCriticNetwork(
                modelFeatures, h1, h2, FeatureExtractor.ACTION_COUNT,
                cfg.allowDeepAllIn(), seed
        );
    }

    private static String normalizeMode(String mode) {
        if (mode == null || mode.trim().isEmpty()) return "ONLINE_RL";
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
}