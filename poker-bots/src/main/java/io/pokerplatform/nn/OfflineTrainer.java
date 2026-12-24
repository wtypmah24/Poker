package io.pokerplatform.nn;

import io.pokerplatform.nn.ModelEvaluator.EvalStats;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.OptimizerOptions;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Executes offline dataset pretraining epochs (Supervised Behavioral Cloning or Offline Actor-Critic).
 */
final class OfflineTrainer {
    private OfflineTrainer() {
    }

    static void run(
            ActorCriticNetwork net,
            ActorCriticNetwork refAnchor,
            TrainingConfig cfg,
            OptimizerOptions opts,
            List<DatasetSample> datasetSamples,
            int[] featureIndexMap,
            int epochsPlanned,
            boolean runOnlineAfter,
            ModelEvaluator evaluator,
            TrainingProgressTracker tracker,
            Random rng,
            AtomicBoolean stopFlag,
            Consumer<TrainingProgress> onProgress
    ) {
        boolean supervised = !"OFFLINE_AC".equalsIgnoreCase(cfg.offlineAlgorithm());
        int batchSize = Math.max(8, Math.min(2048, cfg.datasetBatchSize()));
        float offlineLr = (float) Math.max(1e-6, cfg.datasetLearningRate());
        float offlineEnt = (float) Math.max(0.0, cfg.entropyCoef());
        float klCoef = opts.useKlAnchor() ? opts.klCoef() : 0f;

        List<DatasetSample> shuffled = new ArrayList<>(datasetSamples);
        for (int epoch = 1; epoch <= epochsPlanned; epoch++) {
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
                tracker.recordAction(bucket);

                if (batch.size() >= batchSize) {
                    runBatch(net, batch, supervised, offlineLr, offlineEnt, refAnchor, klCoef, opts, tracker);
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) {
                runBatch(net, batch, supervised, offlineLr, offlineEnt, refAnchor, klCoef, opts, tracker);
            }

            tracker.setDatasetEpochsCompleted(epoch);
            EvalStats eval = evaluator.evaluate(net);
            tracker.maybeUpdateBest(net, eval, true);
            if (!runOnlineAfter && epoch == epochsPlanned) {
                tracker.setStage1Bb100(eval.bb100());
            }
            tracker.addCheckpoint(-epoch, "OFFLINE_PRETRAIN", eval, false);
            onProgress.accept(tracker.snapshot("RUNNING", "OFFLINE_PRETRAIN", 0, eval.bb100(), eval));
        }
    }

    private static void runBatch(
            ActorCriticNetwork net,
            List<ActorCriticNetwork.TrainingStep> batch,
            boolean supervised,
            float lr,
            float ent,
            ActorCriticNetwork refAnchor,
            float klCoef,
            OptimizerOptions opts,
            TrainingProgressTracker tracker
    ) {
        ActorCriticNetwork.LossMetrics lm = supervised
                ? net.trainSupervisedBatch(batch, lr, ent, opts)
                : net.trainActorCriticBatch(batch, lr, ent, refAnchor, klCoef, opts);
        tracker.recordLosses(lm);
    }
}