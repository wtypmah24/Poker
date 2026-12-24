package io.pokerplatform.arena.repository;

import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.TrainingModels.SavedModelInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Filesystem repository for persisting and inspecting serialized neural network checkpoints (.nn).
 */
public final class ModelRepository {
    private final Path modelsDir;

    public ModelRepository(Path modelsDir) {
        this.modelsDir = modelsDir;
    }

    public List<SavedModelInfo> listSavedModels() throws IOException {
        if (!Files.isDirectory(modelsDir)) {
            return List.of();
        }
        try (var stream = Files.list(modelsDir)) {
            return stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".nn"))
                    .map(this::readModelInfo)
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparingLong(SavedModelInfo::lastModified).reversed())
                    .toList();
        }
    }

    public ActorCriticNetwork loadSafe(String fileName) throws IOException {
        validateFileName(fileName);
        Path path = modelsDir.resolve(fileName);
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Model file not found: " + fileName);
        }
        return ActorCriticNetwork.load(path);
    }

    public String save(String modelName, ActorCriticNetwork network) throws IOException {
        String safeFile = sanitizeFileName(modelName) + ".nn";
        network.save(modelsDir.resolve(safeFile));
        return safeFile;
    }

    public static void validateFileName(String fileName) {
        if (fileName == null
                || fileName.contains("..")
                || fileName.contains("/")
                || fileName.contains("\\")
                || !fileName.endsWith(".nn")) {
            throw new IllegalArgumentException("Invalid model file name: " + fileName);
        }
    }

    private static String sanitizeFileName(String name) {
        String base = (name == null || name.isBlank()) ? "neural-bot" : name.trim();
        return base.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private SavedModelInfo readModelInfo(Path path) {
        try {
            String fname = path.getFileName().toString();
            String display = fname.substring(0, fname.length() - 3);
            int inDim = 0, h1 = 0, h2 = 0, featCount = 0;
            boolean deepAllIn = false;
            try {
                ActorCriticNetwork net = ActorCriticNetwork.load(path);
                inDim = net.inputDim;
                h1 = net.hidden1;
                h2 = net.hidden2;
                deepAllIn = net.allowDeepAllIn;
                featCount = net.featureNames.size();
            } catch (Exception ignored) {
                // Keep basic file metadata if legacy checkpoint metadata cannot be parsed
            }
            return new SavedModelInfo(
                    fname, display,
                    Files.size(path),
                    Files.getLastModifiedTime(path).toMillis(),
                    inDim, h1, h2, deepAllIn, featCount
            );
        } catch (IOException e) {
            return null;
        }
    }
}