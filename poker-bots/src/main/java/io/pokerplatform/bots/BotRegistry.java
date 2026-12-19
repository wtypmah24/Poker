package io.pokerplatform.bots;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Registry and factory for built-in and custom {@link PokerBot} implementations.
 * New bots can be registered here without modifying {@code poker-engine}.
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

    private static final List<BotDescriptor> BUILT_IN_DESCRIPTORS = List.of(
            new BotDescriptor("BALANCED", "Balanced Bot", "BALANCED", "Solid rule-based heuristic bot with pot-odds awareness."),
            new BotDescriptor("TAG", "Tight-Aggressive", "TAG", "Selective starting hands, strong value betting."),
            new BotDescriptor("LAG", "Loose-Aggressive", "LAG", "Wide ranges with higher bluff and raise frequency."),
            new BotDescriptor("RANDOM", "Random Bot", "RANDOM", "Baseline bot picking uniformly among legal actions.")
    );

    private static final Map<String, BotFactory> FACTORIES = Map.of(
            "RANDOM", (id, name, seed) -> new RandomBot(id, name, seed),
            "TAG", (id, name, seed) -> new RuleBasedBot(id, name, RuleBasedBot.Profile.TAG, seed),
            "LAG", (id, name, seed) -> new RuleBasedBot(id, name, RuleBasedBot.Profile.LAG, seed),
            "BALANCED", (id, name, seed) -> new RuleBasedBot(id, name, RuleBasedBot.Profile.BALANCED, seed)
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
        String displayName = baseName.contains("(") ? baseName : baseName + " [" + key + "]";
        return factory.create(id, displayName, seed);
    }

    public static String nextBotName() {
        return BOT_NAMES.get(Math.floorMod(NAME_COUNTER.getAndIncrement(), BOT_NAMES.size()));
    }
}
