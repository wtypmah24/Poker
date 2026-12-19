package io.pokerplatform.backend.store;

import io.pokerplatform.backend.service.TableRoom;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryGameTableRepository implements GameTableRepository {
    private final ConcurrentHashMap<String, TableRoom> tables = new ConcurrentHashMap<>();

    @Override
    public void save(TableRoom table) {
        tables.put(table.tableId(), table);
    }

    @Override
    public Optional<TableRoom> findById(String tableId) {
        return Optional.ofNullable(tables.get(tableId));
    }

    @Override
    public Collection<TableRoom> findAll() {
        return List.copyOf(tables.values());
    }

    @Override
    public void deleteById(String tableId) {
        tables.remove(tableId);
    }
}
