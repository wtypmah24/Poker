package io.pokerplatform.arena.training;

import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralTrainer;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.SavedModelInfo;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages asynchronous neural network training jobs, progress reporting, and model loading.
 */
public final class TrainingService {
    private final BotRepository botRepository;
    private final DatasetRepository datasetRepository;
    private final ModelRepository modelRepository;
    private final TrainingMetadataProvider metadataProvider;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean stopFlag = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<TrainingProgress> progress = new AtomicReference<>(idleProgress());
    private final AtomicReference<TrainingConfig> lastConfig = new AtomicReference<>();

    public TrainingService(
            BotRepository botRepository,
            DatasetRepository datasetRepository,
            ModelRepository modelRepository,
            TrainingMetadataProvider metadataProvider
    ) {
        this.botRepository = botRepository;
        this.datasetRepository = datasetRepository;
        this.modelRepository = modelRepository;
        this.metadataProvider = metadataProvider;
    }

    public TrainingProgress getProgress() {
        return progress.get();
    }

    public TrainingConfig getLastConfig() {
        return lastConfig.get();
    }

    public Map<String, Object> getMetadata() throws IOException {
        return metadataProvider.buildMetadata();
    }

    public List<SavedModelInfo> listSavedModels() throws IOException {
        return modelRepository.listSavedModels();
    }

    public TrainingProgress startTraining(TrainingConfig cfg) throws IOException {
        TrainingConfigValidator.validate(cfg);
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("Training is already running. Wait for completion or click Stop.");
        }

        try {
            ActorCriticNetwork baseModel = (cfg.baseModelFile() != null && !cfg.baseModelFile().isBlank())
                    ? modelRepository.loadSafe(cfg.baseModelFile())
                    : null;

            String mode = TrainingConfigValidator.normalizeMode(cfg.trainingMode());
            boolean needsDataset = "OFFLINE_ONLY".equals(mode) || "OFFLINE_PRETRAIN_THEN_RL".equals(mode);
            List<DatasetSample> datasetSamples = needsDataset
                    ? datasetRepository.filterSamples(cfg.datasetFilter())
                    : List.of();

            if (needsDataset && datasetSamples.isEmpty()) {
                throw new IllegalArgumentException(
                        "No dataset samples match the selected logs and filters. Generate a simulation log or broaden filters."
                );
            }

            int plannedHands = "OFFLINE_ONLY".equals(mode) ? 0 : (cfg.stage1Hands() + cfg.stage2Hands());
            int plannedEpochs = needsDataset ? cfg.datasetEpochs() : 0;

            lastConfig.set(cfg);
            stopFlag.set(false);
            progress.set(initialProgress(cfg, needsDataset, datasetSamples.size(), plannedHands, plannedEpochs));

            var opponentFactory = new TrainingOpponentFactory(botRepository, modelRepository);
            executor.submit(() -> runTrainingTask(cfg, baseModel, datasetSamples, opponentFactory));
            return progress.get();
        } catch (RuntimeException | IOException e) {
            running.set(false);
            throw e;
        }
    }

    public TrainingProgress stopTraining() {
        stopFlag.set(true);
        return progress.get();
    }

    public BotView loadModelIntoArena(String fileName, String botName, long bankroll) throws IOException {
        ActorCriticNetwork net = modelRepository.loadSafe(fileName);
        String name = (botName == null || botName.isBlank())
                ? fileName.substring(0, fileName.length() - 3) + " [NN]"
                : botName.trim();
        return botRepository.registerNeuralBot(name, bankroll, net);
    }

    private void runTrainingTask(
            TrainingConfig cfg,
            ActorCriticNetwork baseModel,
            List<DatasetSample> datasetSamples,
            TrainingOpponentFactory opponentFactory
    ) {
        try {
            var ctx = new NeuralTrainer.TrainingContext(baseModel, datasetSamples, opponentFactory);
            ActorCriticNetwork trained = NeuralTrainer.train(cfg, ctx, stopFlag, progress::set);

            String savedFile = modelRepository.save(cfg.modelName(), trained);
            String registeredBotId = null;
            if (cfg.autoRegisterBot()) {
                BotView bot = botRepository.registerNeuralBot(
                        cfg.modelName() + " [NN]",
                        Math.max(0L, cfg.registeredBankroll()),
                        trained
                );
                registeredBotId = bot.id();
            }

            progress.set(withSavedOutput(progress.get(), savedFile, registeredBotId));
        } catch (Exception e) {
            e.printStackTrace();
            String msg = e.getMessage() == null ? "Training error" : e.getMessage();
            progress.set(withError(progress.get(), msg));
        } finally {
            running.set(false);
        }
    }

    private static TrainingProgress initialProgress(
            TrainingConfig cfg,
            boolean needsDataset,
            int sampleCount,
            int plannedHands,
            int plannedEpochs
    ) {
        return new TrainingProgress(
                "RUNNING", needsDataset ? "OFFLINE_PRETRAIN" : "STAGE_1_VS_HEURISTIC",
                cfg.modelName(), null, null,
                0, plannedHands, 0.0,
                0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), List.of(), null,
                sampleCount, 0, plannedEpochs, "Starting training run..."
        );
    }

    private static TrainingProgress withSavedOutput(
            TrainingProgress cur,
            String savedFileName,
            String registeredBotId
    ) {
        return new TrainingProgress(
                cur.status(), cur.currentStage(), cur.modelName(), savedFileName, registeredBotId,
                cur.handsCompleted(), cur.totalHandsPlanned(), cur.progressPercent(),
                cur.elapsedMillis(), cur.handsPerSecond(),
                cur.baselineBb100(), cur.stage1Bb100(), cur.latestEvalBb100(),
                cur.bestEvalBb100(), cur.latestWinPercent(),
                cur.latestPolicyLoss(), cur.latestValueLoss(), cur.latestEntropy(),
                cur.vpipPercent(), cur.pfrPercent(),
                cur.actionDistributionPercent(), cur.checkpoints(), null,
                cur.datasetSamplesUsed(), cur.datasetEpochsCompleted(), cur.datasetEpochsPlanned(),
                cur.summaryNote()
        );
    }

    private static TrainingProgress withError(TrainingProgress cur, String errorMessage) {
        return new TrainingProgress(
                "ERROR", cur.currentStage(), cur.modelName(), cur.savedFileName(), cur.registeredBotId(),
                cur.handsCompleted(), cur.totalHandsPlanned(), cur.progressPercent(),
                cur.elapsedMillis(), cur.handsPerSecond(),
                cur.baselineBb100(), cur.stage1Bb100(), cur.latestEvalBb100(),
                cur.bestEvalBb100(), cur.latestWinPercent(),
                cur.latestPolicyLoss(), cur.latestValueLoss(), cur.latestEntropy(),
                cur.vpipPercent(), cur.pfrPercent(),
                cur.actionDistributionPercent(), cur.checkpoints(),
                errorMessage,
                cur.datasetSamplesUsed(), cur.datasetEpochsCompleted(), cur.datasetEpochsPlanned(),
                cur.summaryNote()
        );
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