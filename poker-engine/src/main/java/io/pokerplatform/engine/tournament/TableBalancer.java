package io.pokerplatform.engine.tournament;

import java.util.ArrayList;
import java.util.stream.Collectors;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pure multi-table tournament balancing planner.
 * Computes table-break and player-move directives without mutating external state or depending on any framework.
 */
public final class TableBalancer {
    private TableBalancer() {
    }

    public record TableLoad(String tableId, int activePlayers, int maxSeats, boolean handInProgress) {
        public int openSeats() {
            return Math.max(0, maxSeats - activePlayers);
        }
    }

    public record MoveInstruction(String fromTableId, String toTableId) {
    }

    public record BreakInstruction(String tableId) {
    }

    public record BalancePlan(List<BreakInstruction> tablesToBreak, List<MoveInstruction> moves) {
        public boolean isEmpty() {
            return tablesToBreak.isEmpty() && moves.isEmpty();
        }
    }

    /**
     * Plans minimal moves to break redundant tables or rebalance uneven tables (difference >= 2).
     * Only schedules moves out of tables that are NOT currently mid-hand.
     */
    public static BalancePlan plan(List<TableLoad> tables, int maxSeatsPerTable) {
        if (tables == null || tables.size() <= 1) {
            return new BalancePlan(Collections.emptyList(), Collections.emptyList());
        }

        int totalPlayers = tables.stream().mapToInt(TableLoad::activePlayers).sum();
        int minTablesNeeded = Math.max(1, (int) Math.ceil((double) totalPlayers / maxSeatsPerTable));

        List<BreakInstruction> toBreak = new ArrayList<>();
        List<MoveInstruction> moves = new ArrayList<>();

        // 1. Check if we can break a table (consolidate toward final table)
        if (tables.size() > minTablesNeeded) {
            List<TableLoad> breakCandidates = tables.stream()
                    .filter(t -> !t.handInProgress())
                    .sorted(Comparator.comparingInt(TableLoad::activePlayers))
                    .collect(Collectors.toList());
            if (!breakCandidates.isEmpty()) {
                TableLoad victim = breakCandidates.get(0);
                List<TableLoad> targets = tables.stream()
                        .filter(t -> !t.tableId().equals(victim.tableId()))
                        .sorted(Comparator.comparingInt(TableLoad::activePlayers))
                        .collect(Collectors.toList());
                int capacity = targets.stream().mapToInt(TableLoad::openSeats).sum();
                if (capacity >= victim.activePlayers()) {
                    toBreak.add(new BreakInstruction(victim.tableId()));
                    return new BalancePlan(toBreak, moves);
                }
            }
        }

        // 2. Balance uneven tables when max - min >= 2
        List<TableLoad> mutable = new ArrayList<>(tables);
        for (int iter = 0; iter < totalPlayers; iter++) {
            TableLoad largest = mutable.stream()
                    .filter(t -> !t.handInProgress())
                    .max(Comparator.comparingInt(TableLoad::activePlayers))
                    .orElse(null);
            TableLoad smallest = mutable.stream()
                    .min(Comparator.comparingInt(TableLoad::activePlayers))
                    .orElse(null);
            if (largest == null || smallest == null || largest.tableId().equals(smallest.tableId())) {
                break;
            }
            if (largest.activePlayers() - smallest.activePlayers() < 2) {
                break;
            }
            moves.add(new MoveInstruction(largest.tableId(), smallest.tableId()));
            mutable.remove(largest);
            mutable.remove(smallest);
            mutable.add(new TableLoad(largest.tableId(), largest.activePlayers() - 1, largest.maxSeats(), false));
            mutable.add(new TableLoad(smallest.tableId(), smallest.activePlayers() + 1, smallest.maxSeats(), smallest.handInProgress()));
        }

        return new BalancePlan(toBreak, moves);
    }
}
