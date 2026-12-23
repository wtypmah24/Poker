package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.simulation.DatasetCollector.PendingDecision;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GameException;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.nn.FeatureExtractor;
import io.pokerplatform.nn.OpponentTracker;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Executes a single poker hand on {@link TableEngine} and optionally records bot decisions.
 */
final class HandRunner {
    private static final int MAX_ACTIONS_PER_HAND = 500;

    private HandRunner() {
    }

    static void playCurrentHand(
            TableEngine engine,
            Map<String, PokerBot> botMap,
            List<PendingDecision> decisions,
            OpponentTracker tracker
    ) {
        int guard = 0;
        Set<String> preflopRaisers = new HashSet<>();

        while (engine.phase().isBettingPhase() && guard++ < MAX_ACTIONS_PER_HAND) {
            String activeId = engine.activePlayerId();
            if (activeId == null) {
                break;
            }
            PokerBot bot = botMap.get(activeId);
            PlayerView view = engine.getPlayerView(activeId);

            float[] feats = null;
            boolean[] mask = null;
            if (decisions != null && decisions.size() < DatasetCollector.MAX_DATASET_SAMPLES) {
                OpponentTracker.OpponentSummary oppSummary = tracker.snapshotFor(view, activeId);
                feats = FeatureExtractor.extract(view, preflopRaisers.contains(activeId), 0, oppSummary);
                mask = FeatureExtractor.legalActionMask(view, false);
            }

            PlayerAction applied = applyWithFallback(engine, bot, activeId, view);

            if (decisions != null && feats != null) {
                int bucket = FeatureExtractor.mapActionToBucket(applied, view);
                decisions.add(new PendingDecision(activeId, feats, mask, bucket, view.phase().name()));
            }
            if (view.phase() == GamePhase.PRE_FLOP && isAggressiveAction(applied.type())) {
                preflopRaisers.add(activeId);
            }
        }
    }

    private static PlayerAction applyWithFallback(
            TableEngine engine,
            PokerBot bot,
            String activeId,
            PlayerView view
    ) {
        try {
            PlayerAction action = bot.decide(view);
            engine.applyAction(action);
            return action;
        } catch (GameException ex) {
            LegalActions legal = view.legalActions();
            PlayerAction fallback;
            if (legal.canCheck()) {
                fallback = PlayerAction.check(activeId);
            } else if (legal.canCall()) {
                fallback = PlayerAction.call(activeId);
            } else {
                fallback = PlayerAction.fold(activeId);
            }
            engine.applyAction(fallback);
            return fallback;
        }
    }

    private static boolean isAggressiveAction(ActionType type) {
        return type == ActionType.BET || type == ActionType.RAISE || type == ActionType.ALL_IN;
    }
}