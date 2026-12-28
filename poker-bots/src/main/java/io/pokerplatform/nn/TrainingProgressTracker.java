package io.pokerplatform.nn;

import io.pokerplatform.nn.ModelEvaluator.EvalStats;
import java.util.Collections;
import io.pokerplatform.nn.TrainingModels.EvalCheckpoint;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.util.ArrayList;
import java.util.List;

/**
 * Tracks training metrics, action distributions, best checkpoint snapshots, and builds {@link TrainingProgress}.
 */
final class TrainingProgressTracker {
    private final String modelName;
    private final int totalHandsPlanned;
    private final int datasetSamplesUsed;
    private final int datasetEpochsPlanned;
    private final String summaryNote;
    private final long startNs;
    private final double baselineBb100;
    private final boolean gateByVpip;
    private final double vpipMin;
    private final double vpipMax;

    private final List<EvalCheckpoint> checkpoints = new ArrayList<>();
    private final long[] actionCounts = new long[FeatureExtractor.ACTION_COUNT];

    private double stage1Bb100 = 0.0;
    private double bestBb100 = -99999.0;
    private ActorCriticNetwork bestNet;
    private double lastPolicyLoss = 0.0;
    private double lastValueLoss = 0.0;
    private double lastEntropy = 1.6;
    private int datasetEpochsCompleted = 0;

    TrainingProgressTracker(
            String modelName,
            int totalHandsPlanned,
            int datasetSamplesUsed,
            int datasetEpochsPlanned,
            String summaryNote,
            long startNs,
            double baselineBb100,
            ActorCriticNetwork initialNet,
            boolean gateByVpip,
            double vpipMin,
            double vpipMax
    ) {
        this.modelName = modelName;
        this.totalHandsPlanned = totalHandsPlanned;
        this.datasetSamplesUsed = datasetSamplesUsed;
        this.datasetEpochsPlanned = datasetEpochsPlanned;
        this.summaryNote = summaryNote;
        this.startNs = startNs;
        this.baselineBb100 = baselineBb100;
        this.bestNet = initialNet.copySnapshot();
        this.gateByVpip = gateByVpip;
        this.vpipMin = vpipMin;
        this.vpipMax = vpipMax;
    }

    void recordAction(int bucket) {
        actionCounts[bucket]++;
    }

    void recordLosses(ActorCriticNetwork.LossMetrics lm) {
        lastPolicyLoss = lm.policyLoss();
        lastValueLoss = lm.valueLoss();
        lastEntropy = lm.entropy();
    }

    void setDatasetEpochsCompleted(int epochs) {
        this.datasetEpochsCompleted = epochs;
    }

    void setStage1Bb100(double stage1Bb100) {
        this.stage1Bb100 = stage1Bb100;
    }

    double stage1Bb100() {
        return stage1Bb100;
    }

    ActorCriticNetwork selectBestOrFallback(ActorCriticNetwork currentNet) {
        return bestBb100 < -90000.0 ? currentNet.copySnapshot() : bestNet;
    }

    void addCheckpoint(int stepIndex, String stage, EvalStats eval, boolean allowBestUpdate) {
        boolean healthyVpip = !gateByVpip || (eval.vpipPct() >= vpipMin && eval.vpipPct() <= vpipMax);
        if (allowBestUpdate && healthyVpip && eval.bb100() >= bestBb100) {
            bestBb100 = eval.bb100();
            // Caller passes current snapshot separately via updateBestIfEligible when needed
        }
        checkpoints.add(new EvalCheckpoint(
                stepIndex, stage,
                round2(eval.bb100()), round2(eval.winPct()),
                round4(lastPolicyLoss), round4(lastValueLoss), round4(lastEntropy),
                round2(eval.vpipPct()), round2(eval.pfrPct())
        ));
    }

    void maybeUpdateBest(ActorCriticNetwork net, EvalStats eval, boolean eligible) {
        boolean healthyVpip = !gateByVpip || (eval.vpipPct() >= vpipMin && eval.vpipPct() <= vpipMax);
        if (eligible && healthyVpip && eval.bb100() >= bestBb100) {
            bestBb100 = eval.bb100();
            bestNet = net.copySnapshot();
        }
    }

    TrainingProgress snapshot(String status, String stage, int completedHands, double stage1OrEvalBb100, EvalStats latest) {
        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        double hps = completedHands / (elapsedMs / 1000.0);
        double pct;
        if (totalHandsPlanned > 0) {
            pct = (completedHands * 100.0) / totalHandsPlanned;
        } else if (datasetEpochsPlanned > 0) {
            pct = (datasetEpochsCompleted * 100.0) / datasetEpochsPlanned;
        } else {
            pct = 100.0;
        }
        double best = checkpoints.stream().mapToDouble(EvalCheckpoint::bbPer100).max().orElse(latest.bb100());

        long totalAct = 0;
        for (long c : actionCounts) totalAct += c;
        List<Double> dist = new ArrayList<>(actionCounts.length);
        for (long c : actionCounts) {
            dist.add(totalAct == 0 ? 0.0 : round2((c * 100.0) / totalAct));
        }

        return new TrainingProgress(
                status, stage, modelName, null, null,
                completedHands, totalHandsPlanned, round2(pct),
                elapsedMs, round2(hps),
                round2(baselineBb100), round2(stage1OrEvalBb100),
                round2(latest.bb100()), round2(best), round2(latest.winPct()),
                round4(lastPolicyLoss), round4(lastValueLoss), round4(lastEntropy),
                round2(latest.vpipPct()), round2(latest.pfrPct()),
                dist, Collections.unmodifiableList(new ArrayList<>(checkpoints)), null,
                datasetSamplesUsed, datasetEpochsCompleted, datasetEpochsPlanned,
                summaryNote
        );
    }

    static double round2(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.round(v * 100.0) / 100.0;
    }

    static double round4(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.round(v * 10000.0) / 10000.0;
    }
}