package io.pokerplatform.arena.training;

import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.nn.FeatureExtractor;
import io.pokerplatform.nn.TrainingModels.SavedModelInfo;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds UI metadata for the AI Training Lab: feature groups, opponent catalog, presets, and defaults.
 */
public final class TrainingMetadataProvider {
    private static final Map<String, String> FEATURE_GROUP_LABELS = Map.of(
            "phase", "Street / Phase",
            "hole", "Hole Cards",
            "hand", "Made Hand Rank",
            "draws", "Flush & Straight Draws",
            "board", "Board Texture",
            "mc", "Monte Carlo Equity",
            "pot_stack", "Stacks, Pot & Betting",
            "table_pos", "Position & Multiway",
            "opp_hud", "Opponent HUD Reads"
    );

    private final BotRepository botRepository;
    private final DatasetRepository datasetRepository;
    private final ModelRepository modelRepository;

    public TrainingMetadataProvider(
            BotRepository botRepository,
            DatasetRepository datasetRepository,
            ModelRepository modelRepository
    ) {
        this.botRepository = botRepository;
        this.datasetRepository = datasetRepository;
        this.modelRepository = modelRepository;
    }

    public Map<String, Object> buildMetadata() throws IOException {
        List<SavedModelInfo> models = modelRepository.listSavedModels();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("featureGroups", buildFeatureGroups());
        meta.put("totalFeatures", FeatureExtractor.FEATURE_DIM);
        meta.put("selectableBots", buildSelectableBotCatalog(models));
        meta.put("savedModels", models);
        meta.put("datasets", datasetRepository.listSummaries());
        meta.put("presets", buildPresets());
        meta.put("defaults", new TrainingConfig(
                "AlphaHoldem-custom",
                2,
                128,
                64,
                4000,
                6000,
                0.0008,
                0.015,
                500,
                200,
                "ADAPTIVE_LEAGUE",
                true,
                0
        ));
        return meta;
    }

    private static List<Map<String, Object>> buildFeatureGroups() {
        List<Map<String, Object>> groups = new ArrayList<>();
        for (var entry : FeatureExtractor.FEATURE_GROUPS.entrySet()) {
            groups.add(Map.of(
                    "id", entry.getKey(),
                    "label", FEATURE_GROUP_LABELS.getOrDefault(entry.getKey(), entry.getKey()),
                    "count", entry.getValue().size(),
                    "features", entry.getValue()
            ));
        }
        return groups;
    }

    private List<Map<String, Object>> buildSelectableBotCatalog(List<SavedModelInfo> models) {
        List<Map<String, Object>> items = new ArrayList<>();

        for (BotRegistry.BotDescriptor d : BotRegistry.catalog()) {
            if ("NEURAL".equalsIgnoreCase(d.type())) {
                continue; // Neural bots are listed individually below via savedModels and arena bots
            }
            items.add(botOption(
                    "BUILTIN:" + d.type(), d.label(),
                    "BUILTIN", d.type(), d.description(),
                    null)
            );
        }

        items.add(botOption(
                "ARCHETYPE:CALLING_STATION",
                "Calling Station",
                "ARCHETYPE",
                "CALLING_STATION",
                "Loose passive archetype calling wide.",
                null)
        );
        items.add(botOption(
                "ARCHETYPE:NIT",
                "Nit",
                "ARCHETYPE",
                "NIT",
                "Ultra-tight archetype playing only premiums.",
                null)
        );
        items.add(botOption("ARCHETYPE:MANIAC", "Maniac", "ARCHETYPE", "MANIAC", "Hyper-aggressive loose raising archetype.", null));
        items.add(botOption("ARCHETYPE:LIMP_TRAPPER", "Limp-Trapper", "ARCHETYPE", "LIMP_TRAPPER", "Limps wide and slow-plays strong hands.", null));

        for (BotView b : botRepository.listAll()) {
            String desc = "CUSTOM".equalsIgnoreCase(b.type())
                    ? String.format("Custom bot (tight=%.2f, agg=%.2f, bluff=%.2f)", b.tightness(), b.aggression(), b.bluffFrequency())
                    : ("Arena pool bot · " + b.type());
            items.add(botOption(b.id(), b.name(), "ARENA", b.type(), desc, null));
        }

        for (SavedModelInfo m : models) {
            String desc = m.hidden1() > 0
                    ? String.format("Saved model (%d→%d→%d%s)", m.inputDim(), m.hidden1(), m.hidden2(), m.allowDeepAllIn() ? ", deep all-in" : "")
                    : "Saved neural network model";
            items.add(botOption("MODEL:" + m.fileName(), m.displayName(), "MODEL", "NEURAL", desc, m.fileName()));
        }

        return items;
    }

    private static Map<String, Object> botOption(
            String id, String name, String source, String type, String description, String modelFile
    ) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("source", source);
        m.put("type", type);
        m.put("description", description);
        m.put("modelFile", modelFile);
        return m;
    }

    private static List<Map<String, Object>> buildPresets() {
        return List.of(
                Map.of(
                        "id", "BALANCED_V4",
                        "label", "Balanced v4",
                        "description", "Standard adaptive league with warmup, KL anchor, and 128×64 network.",
                        "config", Map.ofEntries(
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
                Map.of(
                        "id", "FAST_DEBUG",
                        "label", "Fast Test",
                        "description", "Small 64×32 net, low MC trials, 600 hands for quick iteration.",
                        "config", Map.ofEntries(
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
                Map.of(
                        "id", "DEEP_SELF_PLAY",
                        "label", "Deep Self-Play",
                        "description", "256×128 network with heavy self-play snapshot pool.",
                        "config", Map.ofEntries(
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
                Map.of(
                        "id", "DATASET_BC",
                        "label", "Dataset BC",
                        "description", "Behavioral cloning directly from selected simulation logs.",
                        "config", Map.of(
                                "trainingMode", "OFFLINE_ONLY",
                                "offlineAlgorithm", "SUPERVISED_BC",
                                "datasetEpochs", 5,
                                "datasetBatchSize", 64,
                                "datasetLearningRate", 0.001,
                                "evalHands", 160,
                                "gateByVpip", false
                        )
                ),
                Map.of(
                        "id", "HYBRID_LOG_RL",
                        "label", "Hybrid Log → RL",
                        "description", "Pretrain on filtered gameplay logs, then fine-tune via online RL.",
                        "config", Map.of(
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
                )
        );
    }
}