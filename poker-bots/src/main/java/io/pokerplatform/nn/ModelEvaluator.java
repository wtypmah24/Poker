package io.pokerplatform.nn;

import io.pokerplatform.bots.GtoMathBot;
import io.pokerplatform.bots.HandEventObserver;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.bots.RuleBasedBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GameException;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.nn.NeuralTrainer.OpponentFactory;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Evaluates a candidate {@link ActorCriticNetwork} across rotating seats and benchmark opponent mixes.
 */
final class ModelEvaluator {
    record EvalStats(double bb100, double winPct, double vpipPct, double pfrPct) {
    }

    private final int tableSize;
    private final long sb;
    private final long bb;
    private final long stack;
    private final int targetHands;
    private final int blockLen;
    private final float evalTemp;
    private final int evalMcTrials;
    private final List<OpponentSpec> customEvalOpponents;
    private final OpponentFactory oppFactory;
    private final ActorCriticNetwork v2TrapperAnchor;

    ModelEvaluator(
            int tableSize,
            long sb,
            long bb,
            long stack,
            int targetHands,
            int blockLen,
            float evalTemp,
            int evalMcTrials,
            List<OpponentSpec> customEvalOpponents,
            OpponentFactory oppFactory,
            ActorCriticNetwork v2TrapperAnchor
    ) {
        this.tableSize = tableSize;
        this.sb = sb;
        this.bb = bb;
        this.stack = stack;
        this.targetHands = targetHands;
        this.blockLen = blockLen;
        this.evalTemp = evalTemp;
        this.evalMcTrials = evalMcTrials;
        this.customEvalOpponents = customEvalOpponents;
        this.oppFactory = oppFactory;
        this.v2TrapperAnchor = v2TrapperAnchor;
    }

    EvalStats evaluate(ActorCriticNetwork net) {
        long netChips = 0;
        int handsPlayed = 0;
        int handsWon = 0;
        int vpipCount = 0;
        int pfrCount = 0;

        int safeBlock = Math.max(10, blockLen);
        int blocks = Math.max(2, (int) Math.ceil((double) targetHands / safeBlock));
        boolean useCustomEval = customEvalOpponents != null && !customEvalOpponents.isEmpty();
        Random evalRng = new Random(888_123L);

        for (int b = 0; b < blocks; b++) {
            boolean includeV2 = (b % 2 == 1);
            int nnSeat = (b / 2) % tableSize;

            TableEngine engine = new TableEngine(TableConfig.cashGame("nn-eval", tableSize, sb, bb, stack));
            NeuralPokerBot nnBot = new NeuralPokerBot("nn", "EvalNN", net, evalTemp, evalMcTrials, 888_000L + b);
            Map<String, PokerBot> bots = new HashMap<>();
            bots.put("nn", nnBot);

            for (int seat = 0; seat < tableSize; seat++) {
                if (seat == nnSeat) {
                    engine.seatPlayer(seat, "nn", "EvalNN", stack, true);
                } else {
                    String oid = "eval-opp-" + b + "-" + seat;
                    long seed = 900_000L + b * 31L + seat;
                    PokerBot opp = createEvalOpponent(oid, seed, seat, nnSeat, includeV2, useCustomEval, evalRng);
                    bots.put(oid, opp);
                    engine.seatPlayer(seat, oid, opp.name(), stack, true);
                }
            }
            engine.drainEvents();

            for (int h = 0; h < safeBlock; h++) {
                for (var seat : engine.getSnapshot().seats()) {
                    if (seat.stack() < stack / 2) {
                        engine.rebuy(seat.playerId(), stack - seat.stack());
                    }
                }
                long pre = getStack(engine, "nn");
                engine.startHand(777_000L + b * 1000L + h * 17L);
                handsPlayed++;

                int guard = 0;
                while (engine.phase().isBettingPhase() && guard++ < 400) {
                    String activeId = engine.activePlayerId();
                    if (activeId == null) break;
                    PlayerView view = engine.getPlayerView(activeId);
                    applySafe(engine, activeId, view, bots.get(activeId).decide(view));
                }

                List<GameEvent> events = engine.drainEvents();
                for (PokerBot bot : bots.values()) {
                    if (bot instanceof HandEventObserver observer) {
                        observer.observeHandEvents(bb, events);
                    }
                }

                boolean didVpip = false;
                boolean didPfr = false;
                for (GameEvent ev : events) {
                    if (ev instanceof GameEvent.PlayerActed pa
                            && "nn".equals(pa.playerId())
                            && pa.phase() == GamePhase.PRE_FLOP) {
                        if (pa.action() == ActionType.CALL || pa.action() == ActionType.BET
                                || pa.action() == ActionType.RAISE || pa.action() == ActionType.ALL_IN) {
                            didVpip = true;
                        }
                        if (pa.action() == ActionType.BET || pa.action() == ActionType.RAISE
                                || pa.action() == ActionType.ALL_IN) {
                            didPfr = true;
                        }
                    }
                }
                if (didVpip) vpipCount++;
                if (didPfr) pfrCount++;
                if (engine.phase() == GamePhase.HAND_COMPLETE && engine.getSnapshot().winnerIds().contains("nn")) {
                    handsWon++;
                }
                netChips += (getStack(engine, "nn") - pre);
            }
        }

        double bb100 = handsPlayed == 0 ? 0.0 : ((double) netChips / bb) * (100.0 / handsPlayed);
        double winPct = handsPlayed == 0 ? 0.0 : (handsWon * 100.0) / handsPlayed;
        double vpipPct = handsPlayed == 0 ? 0.0 : (vpipCount * 100.0) / handsPlayed;
        double pfrPct = handsPlayed == 0 ? 0.0 : (pfrCount * 100.0) / handsPlayed;
        return new EvalStats(bb100, winPct, vpipPct, pfrPct);
    }

    private PokerBot createEvalOpponent(
            String oid, long seed, int seat, int nnSeat,
            boolean includeV2, boolean useCustomEval, Random evalRng
    ) {
        if (useCustomEval) {
            OpponentSpec chosen = OpponentResolver.pickWeighted(customEvalOpponents, evalRng);
            return oppFactory.create(chosen, oid, seed);
        }
        if (includeV2 && seat == (nnSeat + 1) % tableSize) {
            return (v2TrapperAnchor != null)
                    ? new NeuralPokerBot(oid, "EvalV2", v2TrapperAnchor, 0.25f, 0, seed)
                    : ArchetypeBots.limpTrapper(oid, "EvalTrapper", seed);
        }
        return (seat % 2 == 1)
                ? new GtoMathBot(oid, "EvalGTO", seed)
                : new RuleBasedBot(oid, "EvalBAL", RuleBasedBot.Profile.BALANCED, seed);
    }

    static void applySafe(TableEngine engine, String activeId, PlayerView view, PlayerAction action) {
        try {
            engine.applyAction(action);
        } catch (GameException ex) {
            LegalActions legal = view.legalActions();
            if (legal.canCheck()) engine.applyAction(PlayerAction.check(activeId));
            else if (legal.canCall()) engine.applyAction(PlayerAction.call(activeId));
            else engine.applyAction(PlayerAction.fold(activeId));
        }
    }

    static long getStack(TableEngine engine, String playerId) {
        for (var s : engine.getSnapshot().seats()) {
            if (playerId.equals(s.playerId())) return s.stack();
        }
        return 0L;
    }
}