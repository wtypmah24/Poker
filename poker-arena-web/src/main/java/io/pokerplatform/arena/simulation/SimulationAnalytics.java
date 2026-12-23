package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationSummary.BigPotEntry;
import io.pokerplatform.arena.model.SimulationSummary.BotSimulationStats;
import io.pokerplatform.arena.model.SimulationSummary.CategoryStat;
import io.pokerplatform.arena.model.SimulationSummary.OpponentReadView;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.stats.HudStats;
import io.pokerplatform.engine.stats.TelemetryTracker;
import io.pokerplatform.engine.view.TableSnapshot;
import io.pokerplatform.nn.NeuralPokerBot;
import io.pokerplatform.nn.OpponentTracker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateless utility methods for telemetry conversion, HUD aggregation, and numeric formatting.
 */
final class SimulationAnalytics {
    private SimulationAnalytics() {
    }

    static Map<String, Long> snapshotStacks(TableEngine engine) {
        Map<String, Long> map = new HashMap<>();
        for (TableSnapshot.FullSeatSnapshot seat : engine.getSnapshot().seats()) {
            map.put(seat.playerId(), seat.stack());
        }
        return map;
    }

    static BotSimulationStats toBotStats(
            HudStats hud,
            BotProfile profile,
            long prevBankroll,
            long newBankroll,
            long invested,
            long finalChips,
            long netChips,
            double bb100,
            double roi,
            double winPct,
            int tourneysPlayed,
            int tourneysWon,
            double sngWinPct,
            int itm,
            double itmPct,
            double avgPlace
    ) {
        return new BotSimulationStats(
                hud.playerId(), profile.name(), profile.type(),
                prevBankroll, newBankroll, invested, finalChips, netChips,
                bb100, roi,
                hud.handsPlayed(), hud.handsWon(), winPct,
                hud.vpipPercent(), hud.pfrPercent(), hud.threeBetPercent(), hud.aggressionFactor(),
                hud.wtsdPercent(), hud.wsdPercent(), hud.wwsfPercent(),
                hud.cbetFlopPercent(), hud.foldToCbetFlopPercent(),
                hud.flopAfqPercent(), hud.turnAfqPercent(), hud.riverAfqPercent(), hud.foldToRiverBetPercent(),
                hud.allInCount(), hud.bestHandDescription(),
                tourneysPlayed, tourneysWon, sngWinPct, itm, itmPct, avgPlace,
                hud.biggestPotWon()
        );
    }

    static List<CategoryStat> toCategoryStats(TelemetryTracker tracker) {
        return tracker.buildCategoryStats().stream()
                .map(c -> new CategoryStat(c.category(), c.count(), c.percent()))
                .toList();
    }

    static List<BigPotEntry> toBigPotEntries(TelemetryTracker tracker) {
        return tracker.buildTopPots().stream()
                .map(e ->
                        new BigPotEntry(e.handNumber(), e.winnerName(), e.potAmount(), e.handDescription()))
                .toList();
    }

    static List<OpponentReadView> collectNeuralReads(
            Map<String, PokerBot> botMap,
            List<BotProfile> profiles
    ) {
        Map<String, String> nameById = new HashMap<>();
        for (BotProfile p : profiles) {
            nameById.put(p.id(), p.name());
        }

        List<OpponentReadView> reads = new ArrayList<>();
        for (PokerBot bot : botMap.values()) {
            if (bot instanceof NeuralPokerBot nb && nb.tracksOpponents()) {
                for (OpponentTracker.OpponentRead r : nb.getOpponentReads()) {
                    reads.add(new OpponentReadView(
                            nb.name(),
                            nameById.getOrDefault(r.playerId(), r.playerId()),
                            r.archetype(),
                            r.handsObserved(),
                            r.vpipPercent(),
                            r.pfrPercent(),
                            r.flopFoldPercent(),
                            r.trAggroPercent(),
                            r.wtsdPercent()
                    ));
                }
            }
        }
        return reads;
    }

    static double round2(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.round(v * 100.0) / 100.0;
    }

    static String formatSigned(long v) {
        return v >= 0 ? "+" + v : String.valueOf(v);
    }
}