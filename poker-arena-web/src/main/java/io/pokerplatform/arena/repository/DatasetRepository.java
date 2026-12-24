package io.pokerplatform.arena.repository;

import io.pokerplatform.nn.TrainingModels.DatasetFilter;
import io.pokerplatform.nn.TrainingModels.DatasetPreview;
import io.pokerplatform.nn.TrainingModels.DatasetSample;
import io.pokerplatform.nn.TrainingModels.DatasetSummary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thread-safe bounded repository for recorded gameplay logs, supporting filtering and previews.
 */
public final class DatasetRepository {
    public static final int MAX_DATASETS = 20;

    private record StoredDataset(DatasetSummary summary, List<DatasetSample> samples) {
    }

    private final Map<String, StoredDataset> datasets = Collections.synchronizedMap(new LinkedHashMap<>());

    public void save(DatasetSummary summary, List<DatasetSample> samples) {
        if (summary == null || samples == null || samples.isEmpty()) {
            return;
        }
        synchronized (datasets) {
            datasets.put(summary.id(), new StoredDataset(summary, List.copyOf(samples)));
            while (datasets.size() > MAX_DATASETS) {
                String oldestKey = datasets.keySet().iterator().next();
                datasets.remove(oldestKey);
            }
        }
    }

    public List<DatasetSummary> listSummaries() {
        synchronized (datasets) {
            List<DatasetSummary> out = new ArrayList<>(datasets.size());
            for (StoredDataset ds : datasets.values()) {
                out.add(ds.summary());
            }
            Collections.reverse(out);
            return out;
        }
    }

    public boolean deleteById(String id) {
        return datasets.remove(id) != null;
    }

    public List<DatasetSample> filterSamples(DatasetFilter filter) {
        FilterCriteria criteria = FilterCriteria.from(filter);
        List<DatasetSample> out = new ArrayList<>();
        synchronized (datasets) {
            for (StoredDataset ds : datasets.values()) {
                if (criteria.matchesDataset(ds.summary().id())) {
                    continue;
                }
                for (DatasetSample sample : ds.samples()) {
                    if (criteria.matchesSample(sample)) {
                        out.add(sample);
                    }
                }
            }
        }
        return out;
    }

    public DatasetPreview preview(DatasetFilter filter) {
        FilterCriteria criteria = FilterCriteria.from(filter);
        int selectedDatasets = 0;
        int matchingSamples = 0;
        Set<String> handKeys = new HashSet<>();
        Set<String> matchedBots = new LinkedHashSet<>();
        Map<String, Integer> phaseCounts = new LinkedHashMap<>();
        Map<String, Integer> actionCounts = new LinkedHashMap<>();

        synchronized (datasets) {
            for (StoredDataset ds : datasets.values()) {
                if (criteria.matchesDataset(ds.summary().id())) {
                    continue;
                }
                selectedDatasets++;
                for (DatasetSample sample : ds.samples()) {
                    if (criteria.matchesSample(sample)) {
                        matchingSamples++;
                        handKeys.add(ds.summary().id() + "#" + sample.handNumber());
                        matchedBots.add(sample.playerName());
                        phaseCounts.merge(sample.phase(), 1, Integer::sum);
                        actionCounts.merge(String.valueOf(sample.actionBucket()), 1, Integer::sum);
                    }
                }
            }
        }
        return new DatasetPreview(
                selectedDatasets,
                handKeys.size(),
                matchingSamples,
                new ArrayList<>(matchedBots),
                phaseCounts,
                actionCounts
        );
    }

    private record FilterCriteria(
            DatasetFilter raw,
            Set<String> datasetIds,
            Set<String> playerNames,
            Set<String> phases
    ) {
        static FilterCriteria from(DatasetFilter filter) {
            DatasetFilter f = filter != null ? filter : DatasetFilter.empty();
            return new FilterCriteria(
                    f,
                    f.datasetIds().isEmpty() ? null : new HashSet<>(f.datasetIds()),
                    f.playerNames().isEmpty() ? null : new HashSet<>(f.playerNames()),
                    f.phases().isEmpty() ? null : new HashSet<>(f.phases())
            );
        }

        boolean matchesDataset(String datasetId) {
            return datasetIds != null && !datasetIds.contains(datasetId);
        }

        boolean matchesSample(DatasetSample s) {
            if (playerNames != null && !playerNames.contains(s.playerName())) return false;
            if (phases != null && !phases.contains(s.phase())) return false;
            if (raw.showdownOnly() && !s.reachedShowdown()) return false;
            if (raw.winnersOnly() && !s.wonHand()) return false;
            return s.potBb() >= raw.minPotBb();
        }
    }
}