package io.pokerplatform.arena.repository;

import io.pokerplatform.arena.model.SimulationSummary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe bounded history of executed arena simulations.
 */
public final class SimulationRepository {
    private static final int MAX_HISTORY = 30;

    private final List<SimulationSummary> history = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger simSeq = new AtomicInteger(1);

    public String nextId() {
        return "sim-" + simSeq.getAndIncrement();
    }

    public void save(SimulationSummary summary) {
        synchronized (history) {
            history.addFirst(summary);
            if (history.size() > MAX_HISTORY) {
                history.removeLast();
            }
        }
    }

    public List<SimulationSummary> listAll() {
        synchronized (history) {
            return List.copyOf(history);
        }
    }

    public SimulationSummary findById(String id) {
        synchronized (history) {
            return history.stream()
                    .filter(s -> s.simulationId().equals(id))
                    .findFirst()
                    .orElse(null);
        }
    }
}