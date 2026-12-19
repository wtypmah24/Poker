package io.pokerplatform.backend.store;

import io.pokerplatform.backend.service.TournamentRoom;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryTournamentRepository implements TournamentRepository {
    private final ConcurrentHashMap<String, TournamentRoom> tournaments = new ConcurrentHashMap<>();

    @Override
    public void save(TournamentRoom tournament) {
        tournaments.put(tournament.tournamentId(), tournament);
    }

    @Override
    public Optional<TournamentRoom> findById(String tournamentId) {
        return Optional.ofNullable(tournaments.get(tournamentId));
    }

    @Override
    public Collection<TournamentRoom> findAll() {
        return List.copyOf(tournaments.values());
    }

    @Override
    public void deleteById(String tournamentId) {
        tournaments.remove(tournamentId);
    }
}
