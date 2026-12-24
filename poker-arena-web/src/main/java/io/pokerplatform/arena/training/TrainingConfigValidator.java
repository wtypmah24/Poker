package io.pokerplatform.arena.training;

import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.util.List;

/**
 * Validates {@link TrainingConfig} invariants before launching a training job.
 */
final class TrainingConfigValidator {
    private static final List<String> SUPPORTED_MODES = List.of(
            "ONLINE_RL", "OFFLINE_ONLY", "OFFLINE_PRETRAIN_THEN_RL"
    );

    private TrainingConfigValidator() {
    }

    static void validate(TrainingConfig cfg) {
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

        String mode = normalizeMode(cfg.trainingMode());
        if (!SUPPORTED_MODES.contains(mode)) {
            throw new IllegalArgumentException("Unknown training mode: " + cfg.trainingMode());
        }
        if (!"OFFLINE_ONLY".equals(mode) && (cfg.stage1Hands() + cfg.stage2Hands()) < 50) {
            throw new IllegalArgumentException("Total online RL hands (Stage 1 + Stage 2) must be at least 50.");
        }
        if (cfg.vpipMin() < 0 || cfg.vpipMax() > 100 || cfg.vpipMin() > cfg.vpipMax()) {
            throw new IllegalArgumentException("VPIP bounds must satisfy 0 <= min <= max <= 100.");
        }
        if (cfg.baseModelFile() != null && !cfg.baseModelFile().isBlank()) {
            ModelRepository.validateFileName(cfg.baseModelFile());
        }
    }

    static String normalizeMode(String rawMode) {
        return rawMode == null ? "ONLINE_RL" : rawMode.trim().toUpperCase();
    }
}