package io.pokerplatform.engine.game;

/**
 * Authoritative description of legal actions available to the player whose turn it is to act.
 * Bet/raise bounds are expressed as total contribution on the current betting street ("bet/raise to X").
 */
public record LegalActions(
        boolean canFold,
        boolean canCheck,
        boolean canCall,
        long callAmount,
        long callToTotal,
        boolean canBet,
        long minBet,
        long maxBet,
        boolean canRaise,
        long minRaise,
        long maxRaise,
        boolean canAllIn,
        long allInToTotal,
        boolean isFullRaiseAllowed
) {
    public static LegalActions none() {
        return new LegalActions(
                false,
                false,
                false,
                0,
                0,
                false,
                0,
                0,
                false,
                0,
                0,
                false,
                0,
                false
        );
    }
}
