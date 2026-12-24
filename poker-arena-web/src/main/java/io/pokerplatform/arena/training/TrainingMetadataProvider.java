package io.pokerplatform.arena.training;

import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.nn.ArchetypeBots;
import io.pokerplatform.nn.FeatureExtractor;
import io.pokerplatform.nn.TrainingModels.SavedModelInfo;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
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
        meta.put("presets", Arrays.stream(TrainingPreset.values()).map(TrainingPreset::toMap).toList());
        meta.put("defaults", new TrainingConfig(
                "AlphaHoldem-custom",
                2, 128, 64, 4000, 6000,
                0.0008, 0.015, 500, 200,
                "ADAPTIVE_LEAGUE", true, 0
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
            items.add(botOption("BUILTIN:" + d.type(), d.label(), "BUILTIN", d.type(), d.description(), null));
        }

        for (ArchetypeBots.Archetype arch : ArchetypeBots.Archetype.values()) {
            items.add(botOption("ARCHETYPE:" + arch.name(), arch.label(), "ARCHETYPE", arch.name(), arch.description(), null));
        }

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
}