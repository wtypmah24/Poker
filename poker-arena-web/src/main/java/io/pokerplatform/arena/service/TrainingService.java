package io.pokerplatform.arena.service;

import io.pokerplatform.arena.model.ArenaModels.BotView;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralTrainer;
import io.pokerplatform.nn.TrainingModels.SavedModelInfo;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;
import io.pokerplatform.nn.TrainingModels.TrainingProgress;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Управляет фоновым обучением нейробота, сохранением весов в ./models и добавлением в Арену.
 */
public final class TrainingService {
    private static final Path MODELS_DIR = Path.of("models");

    private final ArenaStore store;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean stopFlag = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<ActorCriticNetwork> latestNetwork = new AtomicReference<>();
    private final AtomicReference<TrainingProgress> progress = new AtomicReference<>(idleProgress());

    public TrainingService(ArenaStore store) {
        this.store = store;
    }

    public TrainingProgress getProgress() {
        return progress.get();
    }

    public TrainingProgress startTraining(TrainingConfig cfg) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("Обучение уже выполняется. Дождитесь завершения или нажмите «Остановить».");
        }
        stopFlag.set(false);
        TrainingProgress initial = new TrainingProgress(
                "RUNNING", "STAGE_1_VS_HEURISTIC", cfg.modelName(), null, null,
                0, cfg.stage1Hands() + cfg.stage2Hands(), 0.0,
                0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), List.of(), null
        );
        progress.set(initial);

        executor.submit(() -> {
            try {
                ActorCriticNetwork trained = NeuralTrainer.train(cfg, stopFlag, progress::set);
                latestNetwork.set(trained);

                String safeFile = sanitizeFileName(cfg.modelName()) + ".nn";
                Path modelPath = MODELS_DIR.resolve(safeFile);
                trained.save(modelPath);

                BotView bot = store.registerNeuralBot(cfg.modelName() + " [NN]", 15000, trained);
                TrainingProgress cur = progress.get();
                progress.set(new TrainingProgress(
                        cur.status(), cur.currentStage(), cur.modelName(), safeFile, bot.id(),
                        cur.handsCompleted(), cur.totalHandsPlanned(), cur.progressPercent(),
                        cur.elapsedMillis(), cur.handsPerSecond(),
                        cur.baselineBb100(), cur.stage1Bb100(), cur.latestEvalBb100(),
                        cur.bestEvalBb100(), cur.latestWinPercent(),
                        cur.latestPolicyLoss(), cur.latestValueLoss(), cur.latestEntropy(),
                        cur.vpipPercent(), cur.pfrPercent(),
                        cur.actionDistributionPercent(), cur.checkpoints(), null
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
                        e.getMessage() == null ? "Ошибка обучения" : e.getMessage()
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
                            return new SavedModelInfo(
                                    fname, display,
                                    Files.size(p),
                                    Files.getLastModifiedTime(p).toMillis()
                            );
                        } catch (IOException e) {
                            return null;
                        }
                    })
                    .filter(m -> m != null)
                    .sorted(Comparator.comparingLong(SavedModelInfo::lastModified).reversed())
                    .toList();
        }
    }

    public BotView loadModelIntoArena(String fileName, String botName, long bankroll) throws IOException {
        if (fileName == null || fileName.contains("..") || !fileName.endsWith(".nn")) {
            throw new IllegalArgumentException("Некорректное имя файла модели");
        }
        Path p = MODELS_DIR.resolve(fileName);
        if (!Files.isRegularFile(p)) {
            throw new IllegalArgumentException("Файл модели не найден: " + fileName);
        }
        ActorCriticNetwork net = ActorCriticNetwork.load(p);
        String name = (botName == null || botName.isBlank())
                ? fileName.substring(0, fileName.length() - 3) + " [NN]"
                : botName.trim();
        return store.registerNeuralBot(name, bankroll, net);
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
                List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), List.of(), null
        );
    }
}