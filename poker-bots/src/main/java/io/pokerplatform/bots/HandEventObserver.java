package io.pokerplatform.bots;

import io.pokerplatform.engine.event.GameEvent;

import java.util.List;

/**
 * Optional contract for bots that refine opponent models using completed-hand engine events.
 */
public interface HandEventObserver {
    void observeHandEvents(long bigBlind, List<GameEvent> events);
}