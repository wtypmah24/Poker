package io.pokerplatform.arena.training;

import java.util.Map;

/**
 * Curated training presets exposed to the AI Training Studio UI.
 */
public enum TrainingPreset {
    BALANCED_V4(
            "Balanced v4",
            "Standard adaptive league with warmup, KL anchor, and 128×64 network.",
            Map.ofEntries(
                    Map.entry("trainingMode", "ONLINE_RL"),
                    Map.entry("hidden1", 128),
                    Map.entry("hidden2", 64),
                    Map.entry("stage1Hands", 4000),
                    Map.entry("stage2Hands", 6000),
                    Map.entry("learningRate", 0.0008),
                    Map.entry("entropyCoef", 0.015),
                    Map.entry("imitationWarmup", true),
                    Map.entry("warmupRatio", 0.33),
                    Map.entry("useKlAnchor", true),
                    Map.entry("klCoef", 0.16),
                    Map.entry("stage1Opponent", "ADAPTIVE_LEAGUE"),
                    Map.entry("gateByVpip", true),
                    Map.entry("vpipMin", 12),
                    Map.entry("vpipMax", 32)
            )
    ),
    FAST_DEBUG(
            "Fast Test",
            "Small 64×32 net, low MC trials, 600 hands for quick iteration.",
            Map.ofEntries(
                    Map.entry("trainingMode", "ONLINE_RL"),
                    Map.entry("hidden1", 64),
                    Map.entry("hidden2", 32),
                    Map.entry("stage1Hands", 400),
                    Map.entry("stage2Hands", 200),
                    Map.entry("evalInterval", 200),
                    Map.entry("evalHands", 120),
                    Map.entry("trainMcTrials", 16),
                    Map.entry("evalMcTrials", 32),
                    Map.entry("learningRate", 0.001),
                    Map.entry("entropyCoef", 0.02),
                    Map.entry("imitationWarmup", true),
                    Map.entry("warmupRatio", 0.30),
                    Map.entry("gateByVpip", false)
            )
    ),
    DEEP_SELF_PLAY(
            "Deep Self-Play",
            "256×128 network with heavy self-play snapshot pool.",
            Map.ofEntries(
                    Map.entry("trainingMode", "ONLINE_RL"),
                    Map.entry("hidden1", 256),
                    Map.entry("hidden2", 128),
                    Map.entry("stage1Hands", 3000),
                    Map.entry("stage2Hands", 15000),
                    Map.entry("selfPlaySnapshotProb", 0.65),
                    Map.entry("selfPlayPoolSize", 10),
                    Map.entry("learningRate", 0.0005),
                    Map.entry("entropyCoef", 0.012),
                    Map.entry("imitationWarmup", true),
                    Map.entry("warmupRatio", 0.35),
                    Map.entry("useKlAnchor", true),
                    Map.entry("klCoef", 0.12)
            )
    ),
    DATASET_BC(
            "Dataset BC",
            "Behavioral cloning directly from selected simulation logs.",
            Map.of(
                    "trainingMode", "OFFLINE_ONLY",
                    "offlineAlgorithm", "SUPERVISED_BC",
                    "datasetEpochs", 5,
                    "datasetBatchSize", 64,
                    "datasetLearningRate", 0.001,
                    "evalHands", 160,
                    "gateByVpip", false
            )
    ),
    HYBRID_LOG_RL(
            "Hybrid Log → RL",
            "Pretrain on filtered gameplay logs, then fine-tune via online RL.",
            Map.of(
                    "trainingMode", "OFFLINE_PRETRAIN_THEN_RL",
                    "offlineAlgorithm", "SUPERVISED_BC",
                    "datasetEpochs", 3,
                    "datasetBatchSize", 64,
                    "stage1Hands", 2000,
                    "stage2Hands", 3000,
                    "imitationWarmup", false,
                    "useKlAnchor", true,
                    "klCoef", 0.18
            )
    );

    private final String label;
    private final String description;
    private final Map<String, Object> config;

    TrainingPreset(String label, String description, Map<String, Object> config) {
        this.label = label;
        this.description = description;
        this.config = config;
    }

    public Map<String, Object> toMap() {
        return Map.of(
                "id", name(),
                "label", label,
                "description", description,
                "config", config
        );
    }
}