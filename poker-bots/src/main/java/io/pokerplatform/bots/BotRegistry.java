package io.pokerplatform.bots;

import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralPokerBot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Единый реестр всех покерных ботов (эвристических, случайных и нейросетевых).
 */
public final class BotRegistry {
    public record BotDescriptor(String type, String label, String style, String description) {
    }

    @FunctionalInterface
    public interface BotFactory {
        PokerBot create(String id, String displayName, long seed);
    }

    private static final List<String> BOT_NAMES = List.of(
            "Atlas", "Nova", "Vega", "Orion", "Cipher", "Echo", "Kestrel", "Boreal",
            "Lyra", "Pulse", "Quasar", "Solstice", "Cobalt", "Apex", "Nimbus", "Vector"
    );
    private static final AtomicInteger NAME_COUNTER = new AtomicInteger(0);

    private static volatile ActorCriticNetwork cachedNeuralNetwork;

    private static final List<BotDescriptor> BUILT_IN_DESCRIPTORS = List.of(
            new BotDescriptor("BALANCED", "Balanced Bot", "BALANCED", "Solid rule-based heuristic bot with pot-odds awareness."),
            new BotDescriptor("TAG", "Tight-Aggressive", "TAG", "Selective starting hands, strong value betting."),
            new BotDescriptor("LAG", "Loose-Aggressive", "LAG", "Wide ranges with higher bluff and raise frequency."),
            new BotDescriptor("GTO_MATH", "GTO-Math Bot", "GTO_MATH", "Monte Carlo equity, MDF & polarized sizing math bot."),
            new BotDescriptor("RANDOM", "Random Bot", "RANDOM", "Baseline bot picking uniformly among legal actions."),
            new BotDescriptor("NEURAL", "Neural Bot (RL)", "NEURAL", "Trained Actor-Critic neural network poker bot.")
    );

    private static final Map<String, BotFactory> FACTORIES = Map.of(
            "RANDOM", RandomBot::new,
            "TAG", (id, name, seed) -> new RuleBasedBot(id, name, RuleBasedBot.Profile.TAG, seed),
            "LAG", (id, name, seed) -> new RuleBasedBot(id, name, RuleBasedBot.Profile.LAG, seed),
            "BALANCED", (id, name, seed) -> new RuleBasedBot(id, name, RuleBasedBot.Profile.BALANCED, seed),
            "GTO_MATH", GtoMathBot::new,
            "NEURAL", BotRegistry::createNeuralBot
    );

    private BotRegistry() {
    }

    public static List<BotDescriptor> catalog() {
        return BUILT_IN_DESCRIPTORS;
    }

    public static PokerBot create(String type, String id, String preferredName, long seed) {
        String key = (type == null || type.isBlank()) ? "BALANCED" : type.toUpperCase();
        BotFactory factory = FACTORIES.getOrDefault(key, FACTORIES.get("BALANCED"));
        String baseName = (preferredName == null || preferredName.isBlank())
                ? BOT_NAMES.get(Math.floorMod(NAME_COUNTER.getAndIncrement(), BOT_NAMES.size()))
                : preferredName;
        String displayName = (baseName.contains("(") || baseName.contains("["))
                ? baseName
                : baseName + " [" + key + "]";
        return factory.create(id, displayName, seed);
    }

    public static String nextBotName() {
        return BOT_NAMES.get(Math.floorMod(NAME_COUNTER.getAndIncrement(), BOT_NAMES.size()));
    }

    /**
     * Позволяет обновить веса нейробота в памяти (например, сразу после обучения).
     */
    public static void setNeuralNetwork(ActorCriticNetwork network) {
        cachedNeuralNetwork = network;
    }

    private static PokerBot createNeuralBot(String id, String displayName, long seed) {
        ActorCriticNetwork net = cachedNeuralNetwork;
        if (net == null) {
            net = loadBestNeuralNetwork();
            if (net == null) {
                throw new IllegalStateException(
                        "Модель нейросети не найдена. Положите .nn файл в ./models/ или в poker-bots/src/main/resources/models/neural-bot.nn"
                );
            }
            cachedNeuralNetwork = net;
        }
        float temp = net.inputDim >= 46 ? 0.55f : 0.25f;
        return new NeuralPokerBot(id, displayName, net, temp, seed);
    }

    private static ActorCriticNetwork loadBestNeuralNetwork() {
        // 1. Ищем самый свежий .nn файл в ./models
        Path modelsDir = Path.of("models");
        if (Files.isDirectory(modelsDir)) {
            try (var stream = Files.list(modelsDir)) {
                Path latest = stream
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".nn"))
                        .max(Comparator.comparingLong(p -> {
                            try {
                                return Files.getLastModifiedTime(p).toMillis();
                            } catch (IOException e) {
                                return 0L;
                            }
                        }))
                        .orElse(null);
                if (latest != null) {
                    return ActorCriticNetwork.load(latest);
                }
            } catch (IOException ignored) {
            }
        }

        // 2. Или встроенный ресурс poker-bots/src/main/resources/models/neural-bot.nn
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
        }

        return null;
    }
}