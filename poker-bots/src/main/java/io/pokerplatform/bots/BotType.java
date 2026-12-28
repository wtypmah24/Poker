package io.pokerplatform.bots;

import io.pokerplatform.bots.BotRegistry.BotDescriptor;

/**
 * Canonical enumeration of supported bot archetypes and styles.
 */
public enum BotType {
    BALANCED("Balanced Bot", "Solid rule-based heuristic bot with pot-odds awareness.", true),
    TAG("Tight-Aggressive", "Selective starting hands, strong value betting.", true),
    LAG("Loose-Aggressive", "Wide ranges with higher bluff and raise frequency.", true),
    GTO_MATH("GTO-Math Bot", "Monte Carlo equity, MDF & polarized sizing math bot.", true),
    RANDOM("Random Bot", "Baseline bot picking uniformly among legal actions.", true),
    NEURAL("Neural Bot (RL)", "Trained Actor-Critic neural network poker bot.", true),
    CUSTOM("Custom Tuned Bot", "Configurable bot with tunable tightness, aggression, and bluff frequency.", false);

    private final String label;
    private final String description;
    private final boolean builtIn;

    BotType(String label, String description, boolean builtIn) {
        this.label = label;
        this.description = description;
        this.builtIn = builtIn;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public boolean isBuiltIn() {
        return builtIn;
    }

    public BotDescriptor toDescriptor() {
        return new BotDescriptor(name(), label, name(), description);
    }

    public static BotType fromString(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return BALANCED;
        }
        try {
            return BotType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return BALANCED;
        }
    }
}