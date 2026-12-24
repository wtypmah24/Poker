package io.pokerplatform.bots;

/**
 * Parameter set driving {@link HeuristicEngine} preflop and postflop decisions.
 */
public record HeuristicConfig(
        double preflopCallBase,
        double preflopRaiseBase,
        boolean raiseScalesWithCallPressure,
        double preflopStrongRaiseDelta,
        double preflopStrongRaiseMultiplier,
        double preflopAllInStrength,
        double preflopOpenRaiseFreq,
        double preflopOpenRaiseMultiplier,
        double preflopOpenMinBbMultiplier,
        double preflopCheckBluffScale,
        double preflopDefendBluffScale,
        double bluffFrequency,
        double postflopDrawBonus,
        double postflopBetThreshold,
        double postflopMonsterBetPotFraction,
        double postflopMonsterRaisePotFraction,
        double postflopValueBetFreq,
        double postflopValueRaiseMinStrength,
        double postflopValueRaiseFreq,
        double postflopEquityScale
) {
    public static HeuristicConfig forProfile(RuleBasedBot.Profile profile) {
        return new HeuristicConfig(
                profile.preflopCallThreshold,
                profile.preflopRaiseThreshold,
                false,
                0.14,
                2.8,
                0.90,
                0.72,
                2.3,
                3.0,
                0.60,
                0.40,
                profile.bluffFrequency,
                0.14,
                profile.postflopAggressionThreshold,
                0.75,
                0.85,
                0.72,
                0.70,
                0.55,
                0.85
        );
    }

    public static HeuristicConfig forCustom(double tightness, double aggression, double bluffFrequency) {
        double callBase = 0.25 + tightness * 0.42;
        double raiseBase = callBase + (0.28 - aggression * 0.16);
        return new HeuristicConfig(
                callBase,
                raiseBase,
                true,
                0.12,
                2.3 + aggression,
                0.88,
                0.35 + aggression * 0.55,
                2.2,
                2.8,
                0.70,
                0.50,
                bluffFrequency,
                0.15,
                0.74 - aggression * 0.30,
                0.55 + aggression * 0.40,
                0.60 + aggression * 0.45,
                0.35 + aggression * 0.55,
                0.66,
                aggression * 0.70,
                0.86
        );
    }
}