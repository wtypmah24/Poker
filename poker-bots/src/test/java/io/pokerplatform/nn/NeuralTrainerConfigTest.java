package io.pokerplatform.nn;

import io.pokerplatform.nn.TrainingModels.DatasetFilter;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class NeuralTrainerConfigTest {

    private static List<DatasetSample> syntheticSamples(int count) {
        Random rng = new Random(123L);
        List<DatasetSample> samples = new ArrayList<>(count);
        String[] phases = {"PRE_FLOP", "FLOP", "TURN", "RIVER"};
        for (int i = 0; i < count; i++) {
            float[] feats = new float[FeatureExtractor.FEATURE_DIM];
            for (int f = 0; f < feats.length; f++) {
                feats[f] = rng.nextFloat();
            }
            boolean[] mask = {true, true, true, true, false, false};
            int bucket = i % 4;
            samples.add(new DatasetSample(
                    feats, mask, bucket, (rng.nextFloat() - 0.5f) * 2f,
                    "b1", "Atlas [TAG]", "TAG", phases[i % 4],
                    i / 3 + 1, 8.0 + (i % 10), i % 2 == 0, i % 3 == 0
            ));
        }
        return samples;
    }

    @Test
    void respectsCustomFeatureGroupsCustomOpponentsAndEvalOverrides() {
        List<String> groups = List.of("phase", "hole", "pot_stack");
        int expectedDim = FeatureExtractor.resolveFeatures(groups).size();
        assertTrue(expectedDim > 0 && expectedDim < FeatureExtractor.FEATURE_DIM);

        List<OpponentSpec> opps = List.of(
                new OpponentSpec("BUILTIN:TAG", "TAG", "BUILTIN", "TAG", 2.0, null),
                new OpponentSpec("ARCHETYPE:NIT", "Nit", "ARCHETYPE", "NIT", 1.0, null)
        );
        OpponentSpec teacher = new OpponentSpec("BUILTIN:BALANCED", "Balanced", "BUILTIN", "BALANCED", 1.0, null);

        TrainingConfig cfg = new TrainingConfig(
                "custom-test", 2, 24, 12,
                60, 40,
                0.002, 0.02, 50, 40, "ADAPTIVE_LEAGUE", true, 42L,
                10L, 20L, 2000L, 30,
                true, null, groups,
                opps, opps, teacher,
                0.5, 0.8, 0.9, 0.5, 0,
                0.5, 3, 20, 0.5,
                0.3, 1.5, 0.25, 1e-4, 0.002,
                1.0, 2.0, true, 0.10,
                16, 8, 2.0, 0.01,
                10.0, 5.0,
                "ONLINE_RL", "SUPERVISED_BC", 1, 32, 0.001, DatasetFilter.empty(),
                20, 0.5, 0, false, 10.0, 40.0,
                false, 0L
        );

        List<TrainingProgress> updates = new ArrayList<>();
        ActorCriticNetwork net = NeuralTrainer.train(cfg, NeuralTrainer.TrainingContext.empty(), new AtomicBoolean(false), updates::add);

        assertEquals(expectedDim, net.inputDim);
        assertEquals(24, net.hidden1);
        assertEquals(12, net.hidden2);
        assertTrue(net.allowDeepAllIn);
        assertFalse(updates.isEmpty());
        TrainingProgress last = updates.get(updates.size() - 1);
        assertEquals("COMPLETED", last.status());
        assertEquals(100, last.handsCompleted());
    }

    @Test
    void supportsOfflineDatasetTrainingAndFineTuning() {
        List<DatasetSample> samples = syntheticSamples(120);

        TrainingConfig offlineCfg = new TrainingConfig(
                "offline-bc", 2, 20, 10,
                0, 0,
                0.001, 0.01, 50, 40, "TAG", false, 7L,
                10L, 20L, 2000L, 30,
                false, null, List.of("phase", "hole", "hand", "pot_stack"),
                List.of(), List.of(), null,
                0.0, 0.7, 0.8, 0.5, 0,
                0.4, 3, 0, 0.5,
                0.25, 2.0, 0.3, 1e-4, 0.003,
                1.0, 2.0, true, 0.15,
                16, 8, 2.0, 0.01,
                10.0, 5.0,
                "OFFLINE_ONLY", "SUPERVISED_BC", 2, 32, 0.003, DatasetFilter.empty(),
                20, 0.55, 0, false, 0.0, 100.0,
                false, 0L
        );

        List<TrainingProgress> offlineUpdates = new ArrayList<>();
        var offlineCtx = new NeuralTrainer.TrainingContext(null, samples, NeuralTrainer::defaultCreateOpponent);
        ActorCriticNetwork bcNet = NeuralTrainer.train(offlineCfg, offlineCtx, new AtomicBoolean(false), offlineUpdates::add);

        TrainingProgress offlineLast = offlineUpdates.get(offlineUpdates.size() - 1);
        assertEquals("COMPLETED", offlineLast.status());
        assertEquals(2, offlineLast.datasetEpochsCompleted());
        assertEquals(120, offlineLast.datasetSamplesUsed());

        // Fine-tune the BC model using hybrid OFFLINE_AC + short online RL
        TrainingConfig hybridCfg = new TrainingConfig(
                "hybrid-ft", 2, 999, 999,
                40, 20,
                0.001, 0.01, 30, 40, "BALANCED", false, 9L,
                10L, 20L, 2000L, 30,
                false, "ignored.nn", List.of("phase"),
                List.of(), List.of(), null,
                0.0, 0.7, 0.8, 0.5, 0,
                0.4, 3, 0, 0.5,
                0.25, 2.0, 0.3, 1e-4, 0.003,
                1.0, 2.0, true, 0.15,
                16, 8, 2.0, 0.01,
                10.0, 5.0,
                "OFFLINE_PRETRAIN_THEN_RL", "OFFLINE_AC", 1, 32, 0.001, DatasetFilter.empty(),
                20, 0.55, 0, false, 0.0, 100.0,
                false, 0L
        );
        List<TrainingProgress> hybridUpdates = new ArrayList<>();
        var hybridCtx = new NeuralTrainer.TrainingContext(bcNet, samples, NeuralTrainer::defaultCreateOpponent);
        ActorCriticNetwork ftNet = NeuralTrainer.train(hybridCfg, hybridCtx, new AtomicBoolean(false), hybridUpdates::add);

        // Fine-tuning must preserve base checkpoint dimensions
        assertEquals(bcNet.inputDim, ftNet.inputDim);
        assertEquals(bcNet.hidden1, ftNet.hidden1);
        assertEquals(bcNet.hidden2, ftNet.hidden2);
        TrainingProgress hybridLast = hybridUpdates.get(hybridUpdates.size() - 1);
        assertEquals("COMPLETED", hybridLast.status());
        assertEquals(1, hybridLast.datasetEpochsCompleted());
        assertEquals(60, hybridLast.handsCompleted());
    }

    @Test
    void legacy13ArgConstructorRemainsCompatible() {
        TrainingConfig cfg = new TrainingConfig(
                "legacy", 2, 16, 8, 50, 0,
                0.001, 0.015, 50, 40, "RANDOM", false, 5L
        );
        List<TrainingProgress> updates = new ArrayList<>();
        ActorCriticNetwork net = NeuralTrainer.train(cfg, new AtomicBoolean(false), updates::add);
        assertEquals(FeatureExtractor.FEATURE_DIM, net.inputDim);
        assertEquals("COMPLETED", updates.get(updates.size() - 1).status());
    }
}
