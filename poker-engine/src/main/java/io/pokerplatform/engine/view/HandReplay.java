package io.pokerplatform.engine.view;

import io.pokerplatform.engine.event.GameEvent;
import java.util.ArrayList;
import java.util.Collections;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;

import java.util.List;

/**
 * Complete deterministic record of a single hand, sufficient to reproduce every event identically.
 */
public record HandReplay(
        long handNumber,
        long seed,
        TableConfig config,
        int previousButtonSeat,
        List<InitialSeat> initialSeats,
        List<PlayerAction> actions,
        List<GameEvent> events
) {
    public record InitialSeat(int seatIndex, String playerId, String displayName, boolean isBot, long stack) {
    }

    public HandReplay {
        initialSeats = Collections.unmodifiableList(new ArrayList<>(initialSeats));
        actions = Collections.unmodifiableList(new ArrayList<>(actions));
        events = Collections.unmodifiableList(new ArrayList<>(events));
    }

    /**
     * Re-executes this hand from scratch on a fresh {@link TableEngine} using the recorded seed and actions.
     * Returns the replayed events so callers can inspect or assert exact determinism.
     */
    public static List<GameEvent> replay(HandReplay replay) {
        TableEngine engine = new TableEngine(replay.config());
        engine.drainEvents();
        for (InitialSeat seat : replay.initialSeats()) {
            engine.seatPlayer(seat.seatIndex(), seat.playerId(), seat.displayName(), seat.stack(), seat.isBot());
        }
        engine.setButtonSeatForReplay(replay.previousButtonSeat());
        engine.drainEvents();

        engine.startHand(replay.seed());
        for (PlayerAction action : replay.actions()) {
            engine.applyAction(action);
        }
        return engine.drainEvents();
    }
}
