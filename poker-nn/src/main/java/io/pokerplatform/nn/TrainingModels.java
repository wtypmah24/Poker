package io.pokerplatform.nn;

import java.util.List;

public final class TrainingModels {
    private TrainingModels() {
    }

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
            long seed
    ) {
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
            long lastModified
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
            String errorMessage
    ) {
    }
}