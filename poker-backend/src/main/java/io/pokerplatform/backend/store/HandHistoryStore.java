package io.pokerplatform.backend.store;

import io.pokerplatform.backend.dto.HandHistoryDtos;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for completed hand summaries and deterministic replays.
 */
public interface HandHistoryStore {
    void record(String tableId, HandHistoryDtos.StoredHand hand);
    List<HandHistoryDtos.HandSummary> findRecentSummaries(String tableId, int limit);
    Optional<HandHistoryDtos.HandReplayDto> findReplay(String tableId, long handNumber);
}
