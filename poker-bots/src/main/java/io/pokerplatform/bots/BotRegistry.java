package io.pokerplatform.bots;

import io.pokerplatform.nn.ActorCriticNetwork;
import java.nio.file.Paths;
import io.pokerplatform.nn.NeuralPokerBot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Central registry and factory for all poker bots (heuristic, custom-tuned, random, and neural).
 */
public final class BotRegistry {
    /**
     * Standard POJO (with legacy record-style accessors) for Android D8/Jackson compatibility.
     */
    public static final class BotDescriptor {
        private final String type;
        private final String label;
        private final String style;
        private final String description;

        public BotDescriptor(String type, String label, String style, String description) {
            this.type = type;
            this.label = label;
            this.style = style;
            this.description = description;
        }

        public String getType() { return type; }
        public String getLabel() { return label; }
        public String getStyle() { return style; }
        public String getDescription() { return description; }

        public String type() { return type; }
        public String label() { return label; }
        public String style() { return style; }
        public String description() { return description; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof BotDescriptor that)) return false;
            return Objects.equals(type, that.type)
                    && Objects.equals(label, that.label)
                    && Objects.equals(style, that.style)
                    && Objects.equals(description, that.description);
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, label, style, description);
        }

        @Override
        public String toString() {
            return "BotDescriptor{type='" + type + "', label='" + label + "'}";
        }
    }

    private static final List<String> BOT_NAMES = Collections.unmodifiableList(Arrays.asList(
            "Atlas", "Nova", "Vega", "Orion", "Cipher", "Echo", "Kestrel", "Boreal",
            "Lyra", "Pulse", "Quasar", "Solstice", "Cobalt", "Apex", "Nimbus", "Vector"
    ));
    private static final AtomicInteger NAME_COUNTER = new AtomicInteger(0);

    private static final List<BotDescriptor> BUILT_IN_DESCRIPTORS = Collections.unmodifiableList(
            Arrays.stream(BotType.values())
                    .filter(BotType::isBuiltIn)
                    .map(BotType::toDescriptor)
                    .collect(Collectors.toList())
    );

    private static final List<BotDescriptor> ALL_DESCRIPTORS = Collections.unmodifiableList(
            Arrays.stream(BotType.values())
                    .map(BotType::toDescriptor)
                    .collect(Collectors.toList())
    );

    private static volatile ActorCriticNetwork cachedNeuralNetwork;

    private BotRegistry() {
    }

    public static List<BotDescriptor> catalog() {
        return BUILT_IN_DESCRIPTORS;
    }

    public static List<BotDescriptor> fullCatalog() {
        return ALL_DESCRIPTORS;
    }

    public static PokerBot create(String type, String id, String preferredName, long seed) {
        return create(BotType.fromString(type), id, preferredName, seed);
    }

    public static PokerBot create(BotType botType, String id, String preferredName, long seed) {
        String baseName = (preferredName == null || preferredName.trim().isEmpty())
                ? nextBotName()
                : preferredName;
        String displayName = (baseName.contains("(") || baseName.contains("["))
                ? baseName
                : baseName + " [" + botType.name() + "]";

        return switch (botType) {
            case RANDOM -> new RandomBot(id, displayName, seed);
            case TAG -> new RuleBasedBot(id, displayName, RuleBasedBot.Profile.TAG, seed);
            case LAG -> new RuleBasedBot(id, displayName, RuleBasedBot.Profile.LAG, seed);
            case BALANCED -> new RuleBasedBot(id, displayName, RuleBasedBot.Profile.BALANCED, seed);
            case GTO_MATH -> new GtoMathBot(id, displayName, seed);
            case NEURAL -> createDefaultNeuralBot(id, displayName, seed);
            case CUSTOM -> new ConfigurableBot(id, displayName, 0.50, 0.60, 0.15, seed);
        };
    }

    /**
     * Unified creation entry point supporting built-in styles, custom heuristic sliders,
     * and explicitly supplied neural network checkpoints.
     */
    public static PokerBot create(
            String type,
            String id,
            String name,
            double tightness,
            double aggression,
            double bluffFrequency,
            ActorCriticNetwork customNetwork,
            long seed
    ) {
        BotType botType = BotType.fromString(type);
        if (botType == BotType.NEURAL && customNetwork != null) {
            return createNeural(id, name, customNetwork, seed);
        }
        if (botType == BotType.CUSTOM) {
            return new ConfigurableBot(id, name, tightness, aggression, bluffFrequency, seed);
        }
        return create(botType, id, name, seed);
    }

    public static PokerBot createNeural(String id, String name, ActorCriticNetwork network, long seed) {
        return createNeural(id, name, network, 0.55f, seed);
    }

    public static PokerBot createNeural(
            String id,
            String name,
            ActorCriticNetwork network,
            float highDimTemperature,
            long seed
    ) {
        float temp = network.inputDim >= 46 ? highDimTemperature : 0.25f;
        return new NeuralPokerBot(id, name, network, temp, seed);
    }

    public static String nextBotName() {
        return BOT_NAMES.get(Math.floorMod(NAME_COUNTER.getAndIncrement(), BOT_NAMES.size()));
    }

    /**
     * Updates the in-memory neural network weights used when instantiating default NEURAL bots.
     */
    public static void setNeuralNetwork(ActorCriticNetwork network) {
        cachedNeuralNetwork = network;
    }

    private static PokerBot createDefaultNeuralBot(String id, String displayName, long seed) {
        ActorCriticNetwork net = cachedNeuralNetwork;
        if (net == null) {
            net = loadBestNeuralNetwork();
            if (net == null) {
                throw new IllegalStateException(
                        "Neural network model not found. Place a .nn file in ./models/ or on the classpath at /models/neural-bot.nn"
                );
            }
            cachedNeuralNetwork = net;
        }
        return createNeural(id, displayName, net, seed);
    }

    private static ActorCriticNetwork loadBestNeuralNetwork() {
        Path modelsDir = Paths.get("models");
        if (Files.isDirectory(modelsDir)) {
            try (var stream = Files.list(modelsDir)) {
                Path latest = stream
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".nn"))
                        .max(Comparator.comparingLong(BotRegistry::lastModifiedMillis))
                        .orElse(null);
                if (latest != null) {
                    return ActorCriticNetwork.load(latest);
                }
            } catch (IOException ignored) {
                // Fall back to classpath resource
            }
        }

        try (InputStream is = BotRegistry.class.getResourceAsStream("/models/neural-bot.nn")) {
            if (is != null) {
                Path tmp = Files.createTempFile("pknn-", ".nn");
                try {
                    Files.copy(is, tmp, StandardCopyOption.REPLACE_EXISTING);
                    return ActorCriticNetwork.load(tmp);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
        } catch (IOException ignored) {
            // No bundled model available
        }
        return null;
    }

    private static long lastModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }
}