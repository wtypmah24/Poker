package io.pokerplatform.arena.service;

import io.pokerplatform.arena.bot.ConfigurableBot;
import io.pokerplatform.arena.model.ArenaModels.BotProfile;
import io.pokerplatform.arena.model.ArenaModels.BotView;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.FeatureExtractor;
import io.pokerplatform.nn.NeuralPokerBot;
import io.pokerplatform.nn.NeuralTrainer;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.SavedModelInfo;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages background NN training, validation, opponent/dataset resolution,
 * model inspection, and persistence into ./models.
 */
public final class TrainingService {
    private static final Path MODELS_DIR = Path.of("models");

    private final ArenaStore store;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean stopFlag = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<ActorCriticNetwork> latestNetwork = new AtomicReference<>();
    private final AtomicReference<TrainingProgress> progress = new AtomicReference<>(idleProgress());
    private final AtomicReference<TrainingConfig> lastConfig = new AtomicReference<>();

    public TrainingService(ArenaStore store) {
        this.store = store;
    }

    public TrainingProgress getProgress() {
        return progress.get();
    }

    public TrainingConfig getLastConfig() {
        return lastConfig.get();
    }

    public Map<String, Object> getMetadata() throws IOException {
        List<Map<String, Object>> featureGroups = new ArrayList<>();
        Map<String, String> groupLabels = Map.of(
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
        for (var entry : FeatureExtractor.FEATURE_GROUPS.entrySet()) {
            featureGroups.add(Map.of(
                    "id", entry.getKey(),
                    "label", groupLabels.getOrDefault(entry.getKey(), entry.getKey()),
                    "count", entry.getValue().size(),
                    "features", entry.getValue()
            ));
        }

        List<SavedModelInfo> models = listSavedModels();
        List<Map<String, Object>> selectableBots = buildSelectableBotCatalog(models);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("featureGroups", featureGroups);
        meta.put("totalFeatures", FeatureExtractor.FEATURE_DIM);
        meta.put("selectableBots", selectableBots);
        meta.put("savedModels", models);
        meta.put("datasets", store.listDatasets());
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

    public TrainingProgress startTraining(TrainingConfig cfg) throws IOException {
        validateConfig(cfg);
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("Training is already running. Wait for completion or click Stop.");
        }

        // Resolve optional base model before submitting background task so errors return HTTP 400 cleanly
        final ActorCriticNetwork baseModel = (cfg.baseModelFile() != null && !cfg.baseModelFile().isBlank())
                ? loadSafeModel(cfg.baseModelFile())
                : null;

        // Resolve & filter training dataset samples synchronously so validation errors return HTTP 400
        String mode = cfg.trainingMode() == null ? "ONLINE_RL" : cfg.trainingMode().trim().toUpperCase();
        boolean needsDataset = "OFFLINE_ONLY".equals(mode) || "OFFLINE_PRETRAIN_THEN_RL".equals(mode);
        final List<DatasetSample> datasetSamples = needsDataset
                ? store.filterSamples(cfg.datasetFilter())
                : List.of();
        if (needsDataset && datasetSamples.isEmpty()) {
            running.set(false);
            throw new IllegalArgumentException(
                    "No dataset samples match the selected logs and filters. Generate a simulation log or broaden filters."
            );
        }

        final NeuralTrainer.OpponentFactory oppFactory = buildOpponentFactory();
        final int plannedHands = "OFFLINE_ONLY".equals(mode) ? 0 : (cfg.stage1Hands() + cfg.stage2Hands());
        final int plannedEpochs = needsDataset ? cfg.datasetEpochs() : 0;

        lastConfig.set(cfg);
        stopFlag.set(false);
        TrainingProgress initial = new TrainingProgress(
                "RUNNING", needsDataset ? "OFFLINE_PRETRAIN" : "STAGE_1_VS_HEURISTIC",
                cfg.modelName(), null, null,
                0, plannedHands, 0.0,
                0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), List.of(), null,
                datasetSamples.size(), 0, plannedEpochs, "Starting training run..."
        );
        progress.set(initial);

        executor.submit(() -> {
            try {
                var ctx = new NeuralTrainer.TrainingContext(baseModel, datasetSamples, oppFactory);
                ActorCriticNetwork trained = NeuralTrainer.train(cfg, ctx, stopFlag, progress::set);
                latestNetwork.set(trained);

                String safeFile = sanitizeFileName(cfg.modelName()) + ".nn";
                Path modelPath = MODELS_DIR.resolve(safeFile);
                trained.save(modelPath);

                String registeredBotId = null;
                if (cfg.autoRegisterBot()) {
                    BotView bot = store.registerNeuralBot(
                            cfg.modelName() + " [NN]",
                            Math.max(0L, cfg.registeredBankroll()),
                            trained
                    );
                    registeredBotId = bot.id();
                }

                TrainingProgress cur = progress.get();
                progress.set(new TrainingProgress(
                        cur.status(), cur.currentStage(), cur.modelName(), safeFile, registeredBotId,
                        cur.handsCompleted(), cur.totalHandsPlanned(), cur.progressPercent(),
                        cur.elapsedMillis(), cur.handsPerSecond(),
                        cur.baselineBb100(), cur.stage1Bb100(), cur.latestEvalBb100(),
                        cur.bestEvalBb100(), cur.latestWinPercent(),
                        cur.latestPolicyLoss(), cur.latestValueLoss(), cur.latestEntropy(),
                        cur.vpipPercent(), cur.pfrPercent(),
                        cur.actionDistributionPercent(), cur.checkpoints(), null,
                        cur.datasetSamplesUsed(), cur.datasetEpochsCompleted(), cur.datasetEpochsPlanned(),
                        cur.summaryNote()
                ));
            } catch (Exception e) {
                e.printStackTrace();
                TrainingProgress cur = progress.get();
                progress.set(new TrainingProgress(
                        "ERROR", cur.currentStage(), cur.modelName(), cur.savedFileName(), cur.registeredBotId(),
                        cur.handsCompleted(), cur.totalHandsPlanned(), cur.progressPercent(),
                        cur.elapsedMillis(), cur.handsPerSecond(),
                        cur.baselineBb100(), cur.stage1Bb100(), cur.latestEvalBb100(),
                        cur.bestEvalBb100(), cur.latestWinPercent(),
                        cur.latestPolicyLoss(), cur.latestValueLoss(), cur.latestEntropy(),
                        cur.vpipPercent(), cur.pfrPercent(),
                        cur.actionDistributionPercent(), cur.checkpoints(),
                        e.getMessage() == null ? "Training error" : e.getMessage(),
                        cur.datasetSamplesUsed(), cur.datasetEpochsCompleted(), cur.datasetEpochsPlanned(),
                        cur.summaryNote()
                ));
            } finally {
                running.set(false);
            }
        });

        return progress.get();
    }

    public TrainingProgress stopTraining() {
        stopFlag.set(true);
        return progress.get();
    }

    public List<SavedModelInfo> listSavedModels() throws IOException {
        if (!Files.isDirectory(MODELS_DIR)) {
            return List.of();
        }
        try (var stream = Files.list(MODELS_DIR)) {
            return stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".nn"))
                    .map(p -> {
                        try {
                            String fname = p.getFileName().toString();
                            String display = fname.substring(0, fname.length() - 3);
                            int inDim = 0, h1 = 0, h2 = 0, featCount = 0;
                            boolean deepAllIn = false;
                            try {
                                ActorCriticNetwork net = ActorCriticNetwork.load(p);
                                inDim = net.inputDim;
                                h1 = net.hidden1;
                                h2 = net.hidden2;
                                deepAllIn = net.allowDeepAllIn;
                                featCount = net.featureNames.size();
                            } catch (Exception ignored) {
                            }
                            return new SavedModelInfo(
                                    fname, display,
                                    Files.size(p),
                                    Files.getLastModifiedTime(p).toMillis(),
                                    inDim, h1, h2, deepAllIn, featCount
                            );
                        } catch (IOException e) {
                            return null;
                        }
                    })
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparingLong(SavedModelInfo::lastModified).reversed())
                    .toList();
        }
    }

    public BotView loadModelIntoArena(String fileName, String botName, long bankroll) throws IOException {
        ActorCriticNetwork net = loadSafeModel(fileName);
        String name = (botName == null || botName.isBlank())
                ? fileName.substring(0, fileName.length() - 3) + " [NN]"
                : botName.trim();
        return store.registerNeuralBot(name, bankroll, net);
    }

    private NeuralTrainer.OpponentFactory buildOpponentFactory() {
        Map<String, ActorCriticNetwork> modelCache = new ConcurrentHashMap<>();
        return (spec, playerId, seed) -> {
            String src = spec.source();
            if ("ARENA".equals(src)) {
                BotProfile bp = store.getBot(spec.id());
                if (bp == null) {
                    return BotRegistry.create("BALANCED", playerId, spec.name(), seed);
                }
                if ("NEURAL".equalsIgnoreCase(bp.type())) {
                    ActorCriticNetwork net = store.getNeuralNetwork(bp.id());
                    if (net != null) {
                        float temp = net.inputDim >= 46 ? 0.50f : 0.25f;
                        return new NeuralPokerBot(playerId, bp.name(), net, temp, seed);
                    }
                    return BotRegistry.create("NEURAL", playerId, bp.name(), seed);
                }
                return ConfigurableBot.instantiate(
                        playerId, bp.name(), bp.type(),
                        bp.tightness(), bp.aggression(), bp.bluffFrequency(), seed
                );
            }
            if ("MODEL".equals(src) && spec.modelFile() != null && !spec.modelFile().isBlank()) {
                ActorCriticNetwork net = modelCache.computeIfAbsent(spec.modelFile(), fn -> {
                    try {
                        return loadSafeModel(fn);
                    } catch (IOException e) {
                        return null;
                    }
                });
                if (net != null) {
                    float temp = net.inputDim >= 46 ? 0.45f : 0.25f;
                    return new NeuralPokerBot(playerId, spec.name(), net, temp, seed);
                }
                return BotRegistry.create("BALANCED", playerId, spec.name(), seed);
            }
            return NeuralTrainer.defaultCreateOpponent(spec, playerId, seed);
        };
    }

    private List<Map<String, Object>> buildSelectableBotCatalog(List<SavedModelInfo> models) {
        List<Map<String, Object>> items = new ArrayList<>();

        for (BotRegistry.BotDescriptor d : BotRegistry.catalog()) {
            if ("NEURAL".equalsIgnoreCase(d.type()))
                continue; // represented individually below via savedModels & arena bots
            items.add(botOption("BUILTIN:" + d.type(), d.label(), "BUILTIN", d.type(), d.description(), null));
        }

        items.add(botOption("ARCHETYPE:CALLING_STATION", "Calling Station", "ARCHETYPE", "CALLING_STATION", "Loose passive archetype calling wide.", null));
        items.add(botOption("ARCHETYPE:NIT", "Nit", "ARCHETYPE", "NIT", "Ultra-tight archetype playing only premiums.", null));
        items.add(botOption("ARCHETYPE:MANIAC", "Maniac", "ARCHETYPE", "MANIAC", "Hyper-aggressive loose raising archetype.", null));
        items.add(botOption("ARCHETYPE:LIMP_TRAPPER", "Limp-Trapper", "ARCHETYPE", "LIMP_TRAPPER", "Limps wide and slow-plays strong hands.", null));

        for (BotView b : store.listBots()) {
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
                                "datasetEpochs", 5, "datasetBatchSize", 64,
                                "datasetLearningRate", 0.001,
                                "evalHands", 160, "gateByVpip", false
                        )
                ),
                Map.of(
                        "id", "HYBRID_LOG_RL",
                        "label", "Hybrid Log → RL",
                        "description", "Pretrain on filtered gameplay logs, then fine-tune via online RL.",
                        "config", Map.of(
                                "trainingMode", "OFFLINE_PRETRAIN_THEN_RL",
                                "offlineAlgorithm", "SUPERVISED_BC",
                                "datasetEpochs", 3, "datasetBatchSize", 64,
                                "stage1Hands", 2000, "stage2Hands", 3000,
                                "imitationWarmup", false, "useKlAnchor", true, "klCoef", 0.18
                        )
                )
        );
    }

    private static void validateConfig(TrainingConfig cfg) {
        if (cfg.modelName() == null || cfg.modelName().isBlank()) {
            throw new IllegalArgumentException("Model name cannot be empty.");
        }
        if (cfg.tableSize() < 2 || cfg.tableSize() > 9) {
            throw new IllegalArgumentException("Table size must be between 2 and 9.");
        }
        if (cfg.hidden1() < 8 || cfg.hidden1() > 1024 || cfg.hidden2() < 8 || cfg.hidden2() > 1024) {
            throw new IllegalArgumentException("Hidden layer sizes must be between 8 and 1024.");
        }
        if (cfg.smallBlind() < 1 || cfg.bigBlind() < cfg.smallBlind()) {
            throw new IllegalArgumentException("Big blind must be >= small blind >= 1.");
        }
        if (cfg.startingStack() < cfg.bigBlind() * 2) {
            throw new IllegalArgumentException("Starting stack must be at least 2 BB.");
        }
        if (!Double.isFinite(cfg.learningRate()) || cfg.learningRate() <= 0 || cfg.learningRate() > 0.5) {
            throw new IllegalArgumentException("Learning rate must be in (0, 0.5].");
        }
        if (!Double.isFinite(cfg.entropyCoef()) || cfg.entropyCoef() < 0 || cfg.entropyCoef() > 1.0) {
            throw new IllegalArgumentException("Entropy coefficient must be in [0, 1.0].");
        }
        String mode = cfg.trainingMode() == null ? "ONLINE_RL" : cfg.trainingMode().trim().toUpperCase();
        if (!List.of("ONLINE_RL", "OFFLINE_ONLY", "OFFLINE_PRETRAIN_THEN_RL").contains(mode)) {
            throw new IllegalArgumentException("Unknown training mode: " + cfg.trainingMode());
        }
        if (!"OFFLINE_ONLY".equals(mode) && (cfg.stage1Hands() + cfg.stage2Hands()) < 50) {
            throw new IllegalArgumentException("Total online RL hands (Stage 1 + Stage 2) must be at least 50.");
        }
        if (cfg.vpipMin() < 0 || cfg.vpipMax() > 100 || cfg.vpipMin() > cfg.vpipMax()) {
            throw new IllegalArgumentException("VPIP bounds must satisfy 0 <= min <= max <= 100.");
        }
        if (cfg.baseModelFile() != null && !cfg.baseModelFile().isBlank()) {
            validateModelFileName(cfg.baseModelFile());
        }
    }

    private static ActorCriticNetwork loadSafeModel(String fileName) throws IOException {
        validateModelFileName(fileName);
        Path p = MODELS_DIR.resolve(fileName);
        if (!Files.isRegularFile(p)) {
            throw new IllegalArgumentException("Model file not found: " + fileName);
        }
        return ActorCriticNetwork.load(p);
    }

    private static void validateModelFileName(String fileName) {
        if (fileName == null || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\") || !fileName.endsWith(".nn")) {
            throw new IllegalArgumentException("Invalid model file name: " + fileName);
        }
    }

    private static String sanitizeFileName(String name) {
        String base = (name == null || name.isBlank()) ? "neural-bot" : name.trim();
        return base.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static TrainingProgress idleProgress() {
        return new TrainingProgress(
                "IDLE", "IDLE", "", null, null,
                0, 0, 0.0, 0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0,
                List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), List.of(), null,
                0, 0, 0, "Configure parameters and start training."
        );
    }
}
