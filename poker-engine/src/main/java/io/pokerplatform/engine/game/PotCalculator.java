package io.pokerplatform.engine.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/**
 * Pure side-pot calculator handling arbitrary all-in levels and dead money from folded players.
 */
public final class PotCalculator {
    private PotCalculator() {
    }

    public record Contribution(String playerId, long totalCommitted, boolean folded) {
    }

    /**
     * Computes ordered main and side pots from per-player total hand contributions.
     * Uncalled chips exceeding the second-highest non-folded player are returned via the engine
     * before showdown, though if called with an unmatched level a solo pot is still preserved
     * so total chips are strictly conserved.
     */
    public static List<Pot> calculate(List<Contribution> contributions) {
        TreeSet<Long> levels = new TreeSet<>();
        for (Contribution c : contributions) {
            if (!c.folded() && c.totalCommitted() > 0) {
                levels.add(c.totalCommitted());
            }
        }

        if (levels.isEmpty()) {
            long totalDead = 0;
            List<String> allIds = new ArrayList<>();
            for (Contribution c : contributions) {
                if (c.totalCommitted() > 0) {
                    totalDead += c.totalCommitted();
                    allIds.add(c.playerId());
                }
            }
            return totalDead > 0 ? Collections.unmodifiableList(Arrays.asList(new Pot(totalDead, allIds))) : Collections.emptyList();
        }

        List<Pot> pots = new ArrayList<>(levels.size());
        long prevLevel = 0;
        for (long level : levels) {
            long potAmount = 0;
            List<String> eligible = new ArrayList<>();
            for (Contribution c : contributions) {
                if (c.totalCommitted() > prevLevel) {
                    potAmount += Math.min(c.totalCommitted(), level) - prevLevel;
                }
                if (!c.folded() && c.totalCommitted() >= level) {
                    eligible.add(c.playerId());
                }
            }
            if (potAmount > 0 && !eligible.isEmpty()) {
                // Merge adjacent pots if they have identical eligible players (optimization & cleaner display)
                if (!pots.isEmpty() && pots.get(pots.size() - 1).eligiblePlayerIds().equals(eligible)) {
                    Pot prev = pots.remove(pots.size() - 1);
                    pots.add(new Pot(prev.amount() + potAmount, eligible));
                } else {
                    pots.add(new Pot(potAmount, eligible));
                }
            }
            prevLevel = level;
        }

        // Guard: if any folded player somehow committed above the highest non-folded level, attach to last pot.
        long extraDead = 0;
        for (Contribution c : contributions) {
            if (c.totalCommitted() > prevLevel) {
                extraDead += c.totalCommitted() - prevLevel;
            }
        }
        if (extraDead > 0 && !pots.isEmpty()) {
            Pot last = pots.remove(pots.size() - 1);
            pots.add(new Pot(last.amount() + extraDead, last.eligiblePlayerIds()));
        }

        return pots;
    }
}
