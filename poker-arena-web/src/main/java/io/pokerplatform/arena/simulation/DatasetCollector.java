package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.nn.OpponentTracker;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.DatasetSummary;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Buffers per-decision feature vectors during simulation and converts them into training {@link DatasetSample}s.
 */
final class DatasetCollector {
    static final int MAX_DATASET_SAMPLES = 25_000;

    record PendingDecision(
            String playerId,
            float[] features,
            boolean[] mask,
            int actionBucket,
            String phase
    ) {
    }

    private final Map<String, BotProfile> profileMap = new HashMap<>();
    private final OpponentTracker tracker = new OpponentTracker();
    private final List<DatasetSample> samples = new ArrayList<>();
    private final Map<String, Integer> phaseCounts = new LinkedHashMap<>();
    private final Map<String, Integer> actionCounts = new LinkedHashMap<>();

    DatasetCollector(List<BotProfile> profiles) {
        for (BotProfile p : profiles) {
            profileMap.put(p.id(), p);
        }
    }

    boolean isEnabled() {
        return samples.size() < MAX_DATASET_SAMPLES;
    }

    OpponentTracker tracker() {
        return tracker;
    }

    List<DatasetSample> samples() {
        return samples;
    }

    void finishHand(
            int handNumber,
            long bigBlind,
            Map<String, Long> preStacks,
            Map<String, Long> postStacks,
            List<GameEvent> events,
            List<String> winners,
            List<PendingDecision> decisions
    ) {
        tracker.observeHandEvents(bigBlind, events);
        if (decisions == null || decisions.isEmpty() || !isEnabled()) {
            return;
        }

        long safeBb = Math.max(1L, bigBlind);
        boolean reachedShowdown = false;
        long totalPot = 0L;
        for (GameEvent ev : events) {
            if (ev instanceof GameEvent.HandCompleted hc) {
                reachedShowdown = hc.reachedShowdown();
                totalPot = hc.totalPot();
            }
        }
        double potBb = SimulationAnalytics.round2((double) totalPot / safeBb);
        Set<String> winnerSet = winners != null ? new HashSet<>(winners) : Set.of();

        for (PendingDecision d : decisions) {
            if (samples.size() >= MAX_DATASET_SAMPLES) {
                break;
            }
            BotProfile bp = profileMap.get(d.playerId());
            long delta = postStacks.getOrDefault(d.playerId(), 0L) - preStacks.getOrDefault(d.playerId(), 0L);
            float reward = Math.clamp((float) ((double) delta / (10.0 * safeBb)), -5.0f, 5.0f);
            String pName = bp != null ? bp.name() : d.playerId();
            String pStyle = bp != null ? bp.type() : "UNKNOWN";

            samples.add(new DatasetSample(
                    d.features(),
                    d.mask(),
                    d.actionBucket(),
                    reward,
                    d.playerId(),
                    pName,
                    pStyle,
                    d.phase(),
                    handNumber,
                    potBb,
                    reachedShowdown,
                    winnerSet.contains(d.playerId())
            ));
            phaseCounts.merge(d.phase(), 1, Integer::sum);
            actionCounts.merge(String.valueOf(d.actionBucket()), 1, Integer::sum);
        }
    }

    DatasetSummary buildSummary(
            String simId,
            String mode,
            long sb,
            long bb,
            int handsCount,
            int showdownCount,
            List<BotProfile> profiles
    ) {
        List<String> botNames = profiles.stream().map(BotProfile::name).toList();
        String label =
                simId + " · " + mode + " · " + handsCount + "h · " + sb + "/" + bb + " · " + String.join(", ", botNames);
        return new DatasetSummary(
                simId,
                label,
                mode,
                System.currentTimeMillis(),
                sb,
                bb,
                handsCount,
                samples.size(),
                showdownCount,
                botNames,
                Map.copyOf(phaseCounts),
                Map.copyOf(actionCounts)
        );
    }
}