package io.pokerplatform.nn;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;

public final class TrainingModels {
    private TrainingModels() {
    }

    /**
     * Specification of a single selectable opponent or teacher bot.
     * {@code source}: BUILTIN, ARCHETYPE, ARENA, or MODEL.
     */
    public record OpponentSpec(
            String id,
            String name,
            String source,
            String type,
            double weight,
            String modelFile
    ) {
        public OpponentSpec {
            weight = Double.isFinite(weight) ? Math.max(0.1, Math.min(100.0, weight)) : 1.0;
            source = (source == null || source.trim().isEmpty()) ? "BUILTIN" : source.trim().toUpperCase();
            type = (type == null || type.trim().isEmpty()) ? "GTO_MATH" : type.trim().toUpperCase();
            id = (id == null || id.trim().isEmpty()) ? (source + ":" + (modelFile != null && !modelFile.trim().isEmpty() ? modelFile : type)) : id.trim();
            name = (name == null || name.trim().isEmpty()) ? id : name.trim();
        }
    }

    /**
     * Filter specification for selecting gameplay/hand history samples for offline or hybrid training.
     */
    public record DatasetFilter(
            List<String> datasetIds,
            List<String> playerNames,
            List<String> phases,
            boolean showdownOnly,
            boolean winnersOnly,
            double minPotBb
    ) {
        public static DatasetFilter empty() {
            return new DatasetFilter(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), false, false, 0.0);
        }

        public DatasetFilter {
            datasetIds = datasetIds == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(datasetIds));
            playerNames = playerNames == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(playerNames));
            phases = phases == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(phases));
            minPotBb = Double.isFinite(minPotBb) ? Math.max(0.0, minPotBb) : 0.0;
        }
    }

    /**
     * Single recorded decision sample from simulated gameplay, projected onto a model's features at train time.
     */
    public record DatasetSample(
            float[] features,
            boolean[] mask,
            int actionBucket,
            float rewardReturn,
            String playerId,
            String playerName,
            String playerStyle,
            String phase,
            int handNumber,
            double potBb,
            boolean reachedShowdown,
            boolean wonHand
    ) {
    }

    public record DatasetSummary(
            String id,
            String label,
            String mode,
            long timestamp,
            long smallBlind,
            long bigBlind,
            int handsCount,
            int samplesCount,
            int showdownHandsCount,
            List<String> botNames,
            Map<String, Integer> phaseCounts,
            Map<String, Integer> actionCounts
    ) {
    }

    public record DatasetPreview(
            int selectedDatasets,
            int matchingHands,
            int matchingSamples,
            List<String> matchedBots,
            Map<String, Integer> phaseCounts,
            Map<String, Integer> actionCounts
    ) {
    }

    /**
     * Full optimizer hyperparameters controlling Actor-Critic / Supervised updates.
     */
    public record OptimizerOptions(
            float actorLrScale,
            float criticLrScale,
            float lrDecayFactor,
            float weightDecay,
            float policyWeightDecay,
            float actorGradClip,
            float criticGradClip,
            float klCoef,
            boolean useKlAnchor,
            int onlineBatchHands,
            int warmupBatchHands,
            float warmupLrMultiplier,
            float warmupEntropyCoef,
            float rewardScaleBb,
            float rewardClip
    ) {
        public static OptimizerOptions defaults() {
            return new OptimizerOptions(
                    0.25f, 2.0f, 0.35f,
                    1e-4f, 0.003f,
                    1.0f, 2.0f,
                    0.16f, true,
                    32, 16,
                    2.0f, 0.01f,
                    10.0f, 5.0f
            );
        }
    }

    /**
     * Complete, backward-compatible training configuration.
     */
    public record TrainingConfig(
            String modelName,
            int tableSize,
            int hidden1,
            int hidden2,
            int stage1Hands,
            int stage2Hands,
            double learningRate,
            double entropyCoef,
            int evalInterval,
            int evalHands,
            String stage1Opponent,
            boolean imitationWarmup,
            long seed,
            // Economy & table rotation
            long smallBlind,
            long bigBlind,
            long startingStack,
            int sessionLength,
            // Model options
            boolean allowDeepAllIn,
            String baseModelFile,
            List<String> featureGroups,
            // Individual opponent & teacher selection
            List<OpponentSpec> selectedOpponents,
            List<OpponentSpec> evalOpponents,
            OpponentSpec warmupTeacher,
            // Warmup & exploration schedule
            double warmupRatio,
            double warmupTemp,
            double tempStart,
            double tempEnd,
            int trainMcTrials,
            // Self-play controls
            double selfPlaySnapshotProb,
            int selfPlayPoolSize,
            int selfPlaySnapshotInterval,
            double selfPlayTemp,
            // Optimizer & regularization
            double actorLrScale,
            double criticLrScale,
            double lrDecayFactor,
            double weightDecay,
            double policyWeightDecay,
            double actorGradClip,
            double criticGradClip,
            boolean useKlAnchor,
            double klCoef,
            int onlineBatchHands,
            int warmupBatchHands,
            double warmupLrMultiplier,
            double warmupEntropyCoef,
            double rewardScaleBb,
            double rewardClip,
            // Training mode & offline datasets
            String trainingMode,
            String offlineAlgorithm,
            int datasetEpochs,
            int datasetBatchSize,
            double datasetLearningRate,
            DatasetFilter datasetFilter,
            // Evaluation & model selection
            int evalBlockLength,
            double evalTemp,
            int evalMcTrials,
            boolean gateByVpip,
            double vpipMin,
            double vpipMax,
            // Auto-registration
            boolean autoRegisterBot,
            long registeredBankroll
    ) {
        /**
         * Backward-compatible 13-argument constructor preserving all legacy defaults.
         */
        public TrainingConfig(
                String modelName,
                int tableSize,
                int hidden1,
                int hidden2,
                int stage1Hands,
                int stage2Hands,
                double learningRate,
                double entropyCoef,
                int evalInterval,
                int evalHands,
                String stage1Opponent,
                boolean imitationWarmup,
                long seed
        ) {
            this(
                    modelName, tableSize, hidden1, hidden2,
                    stage1Hands, stage2Hands, learningRate, entropyCoef,
                    evalInterval, evalHands, stage1Opponent, imitationWarmup, seed,
                    10L, 20L, 2000L, 150,
                    false, null, Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList(), null,
                    0.33, 0.70, 0.85, 0.50, 64,
                    0.40, 6, 0, 0.55,
                    0.25, 2.0, 0.35, 1e-4, 0.003,
                    1.0, 2.0, true, 0.16,
                    32, 16, 2.0, 0.01,
                    10.0, 5.0,
                    "ONLINE_RL", "SUPERVISED_BC", 3, 64, learningRate, DatasetFilter.empty(),
                    40, 0.55, 90, true, 12.0, 32.0,
                    true, 15000L
            );
        }

        public OptimizerOptions optimizerOptions() {
            return new OptimizerOptions(
                    (float) actorLrScale,
                    (float) criticLrScale,
                    (float) lrDecayFactor,
                    (float) weightDecay,
                    (float) policyWeightDecay,
                    (float) actorGradClip,
                    (float) criticGradClip,
                    (float) klCoef,
                    useKlAnchor,
                    Math.max(1, onlineBatchHands),
                    Math.max(1, warmupBatchHands),
                    (float) warmupLrMultiplier,
                    (float) warmupEntropyCoef,
                    (float) Math.max(1.0, rewardScaleBb),
                    (float) Math.max(0.5, rewardClip)
            );
        }
    }

    public record EvalCheckpoint(
            int hand,
            String stage,
            double bbPer100,
            double winPercent,
            double policyLoss,
            double valueLoss,
            double entropy,
            double vpipPercent,
            double pfrPercent
    ) {
    }

    public record SavedModelInfo(
            String fileName,
            String displayName,
            long sizeBytes,
            long lastModified,
            int inputDim,
            int hidden1,
            int hidden2,
            boolean allowDeepAllIn,
            int featureCount
    ) {
    }

    public record TrainingProgress(
            String status,
            String currentStage,
            String modelName,
            String savedFileName,
            String registeredBotId,
            int handsCompleted,
            int totalHandsPlanned,
            double progressPercent,
            long elapsedMillis,
            double handsPerSecond,
            double baselineBb100,
            double stage1Bb100,
            double latestEvalBb100,
            double bestEvalBb100,
            double latestWinPercent,
            double latestPolicyLoss,
            double latestValueLoss,
            double latestEntropy,
            double vpipPercent,
            double pfrPercent,
            List<Double> actionDistributionPercent,
            List<EvalCheckpoint> checkpoints,
            String errorMessage,
            int datasetSamplesUsed,
            int datasetEpochsCompleted,
            int datasetEpochsPlanned,
            String summaryNote
    ) {
    }
}
