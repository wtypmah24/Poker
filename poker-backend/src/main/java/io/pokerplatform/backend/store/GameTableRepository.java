package io.pokerplatform.backend.store;

import io.pokerplatform.backend.service.TableRoom;

import java.util.Collection;
import java.util.Optional;

/**
 * Persistence boundary for active poker tables.
 * Currently backed by memory; can be swapped with a durable store without touching {@code poker-engine}.
 */
public interface GameTableRepository {
    void save(TableRoom table);
    Optional<TableRoom> findById(String tableId);
    Collection<TableRoom> findAll();
    void deleteById(String tableId);
}
