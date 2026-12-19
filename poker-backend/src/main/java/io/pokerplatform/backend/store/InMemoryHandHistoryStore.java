package io.pokerplatform.backend.store;

import io.pokerplatform.backend.dto.HandHistoryDtos;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

@Repository
public class InMemoryHandHistoryStore implements HandHistoryStore {
    private static final int MAX_HANDS_PER_TABLE = 100;
    private final ConcurrentHashMap<String, Deque<HandHistoryDtos.StoredHand>> store = new ConcurrentHashMap<>();

    @Override
    public void record(String tableId, HandHistoryDtos.StoredHand hand) {
        Deque<HandHistoryDtos.StoredHand> deque = store.computeIfAbsent(tableId, k -> new ConcurrentLinkedDeque<>());
        deque.addFirst(hand);
        while (deque.size() > MAX_HANDS_PER_TABLE) {
            deque.pollLast();
        }
    }

    @Override
    public List<HandHistoryDtos.HandSummary> findRecentSummaries(String tableId, int limit) {
        Deque<HandHistoryDtos.StoredHand> deque = store.get(tableId);
        if (deque == null) {
            return List.of();
        }
        int capped = Math.max(1, Math.min(limit, MAX_HANDS_PER_TABLE));
        List<HandHistoryDtos.HandSummary> out = new ArrayList<>();
        for (HandHistoryDtos.StoredHand hand : deque) {
            out.add(hand.summary());
            if (out.size() >= capped) {
                break;
            }
        }
        return out;
    }

    @Override
    public Optional<HandHistoryDtos.HandReplayDto> findReplay(String tableId, long handNumber) {
        Deque<HandHistoryDtos.StoredHand> deque = store.get(tableId);
        if (deque == null) {
            return Optional.empty();
        }
        for (HandHistoryDtos.StoredHand hand : deque) {
            if (hand.summary().handNumber() == handNumber) {
                return Optional.of(hand.replay());
            }
        }
        return Optional.empty();
    }
}
