package io.pokerplatform.backend.store;

import io.pokerplatform.backend.service.TournamentRoom;

import java.util.Collection;
import java.util.Optional;

/**
 * Persistence boundary for Sit & Go and Multi-Table tournaments.
 */
public interface TournamentRepository {
    void save(TournamentRoom tournament);
    Optional<TournamentRoom> findById(String tournamentId);
    Collection<TournamentRoom> findAll();
    void deleteById(String tournamentId);
}
