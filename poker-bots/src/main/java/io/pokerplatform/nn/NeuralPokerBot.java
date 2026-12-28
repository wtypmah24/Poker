package io.pokerplatform.nn;

import io.pokerplatform.bots.HandEventObserver;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.List;
import java.util.Random;

/**
 * Neural poker bot backed by {@link ActorCriticNetwork} with live HUD opponent tracking
 * and opponent archetype classification.
 */
public final class NeuralPokerBot implements PokerBot, HandEventObserver {
    public record DecisionStep(ActorCriticNetwork.ForwardPass forward, int actionBucket) {
    }

    private final String id;
    private final String name;
    private final ActorCriticNetwork network;
    private final int[] featureIndexMap;
    private final boolean needsMonteCarlo;
    private final boolean needsOpponentHud;
    private final float temperature;
    private final int mcTrials;
    private final Random random;
    private final OpponentTracker opponentTracker = new OpponentTracker();

    private long currentHandNumber = -1;
    private boolean wasPreflopAggressor = false;

    public NeuralPokerBot(
            String id,
            String name,
            ActorCriticNetwork network,
            float temperature,
            long seed
    ) {
        this(id, name, network, temperature, 200, seed);
    }

    public NeuralPokerBot(
            String id,
            String name,
            ActorCriticNetwork network,
            float temperature,
            int mcTrials,
            long seed
    ) {
        this.id = id;
        this.name = name;
        this.network = network;
        this.featureIndexMap = FeatureExtractor.buildIndexMap(network.featureNames);
        this.needsMonteCarlo = network.featureNames.stream().anyMatch(n -> n.startsWith("mc."));
        this.needsOpponentHud = network.featureNames.stream().anyMatch(n -> n.startsWith("opp."));
        this.temperature = temperature;
        this.mcTrials = mcTrials;
        this.random = new Random(seed);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String style() {
        return "NEURAL";
    }

    public boolean tracksOpponents() {
        return needsOpponentHud;
    }

    @Override
    public void observeHandEvents(long bigBlind, List<GameEvent> events) {
        if (needsOpponentHud) {
            opponentTracker.observeHandEvents(bigBlind, events);
        }
    }

    public List<OpponentTracker.OpponentRead> getOpponentReads() {
        return opponentTracker.getTrackedReads(id);
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        syncHandState(view);

        OpponentTracker.OpponentSummary opp = OpponentTracker.OpponentSummary.NEUTRAL;
        if (needsOpponentHud) {
            opponentTracker.observeView(view, id);
            opp = opponentTracker.snapshotFor(view, id);
        }

        int trials = needsMonteCarlo ? mcTrials : 0;
        float[] full = FeatureExtractor.extract(view, wasPreflopAggressor, trials, opp);
        float[] features = FeatureExtractor.project(full, featureIndexMap);
        boolean[] mask = FeatureExtractor.legalActionMask(view, network.allowDeepAllIn);

        ActorCriticNetwork.ForwardPass fp = network.forward(features, mask, temperature);
        int bucket = ActorCriticNetwork.sampleAction(fp.probs(), mask, random);

        PlayerAction action = FeatureExtractor.toPlayerAction(id, bucket, view);
        updateAggressor(view, action);
        return action;
    }

    private void syncHandState(PlayerView view) {
        if (view.handNumber() != currentHandNumber) {
            currentHandNumber = view.handNumber();
            wasPreflopAggressor = false;
        }
    }

    private void updateAggressor(PlayerView view, PlayerAction action) {
        if (view.phase() == GamePhase.PRE_FLOP && (action.type() == ActionType.BET
                || action.type() == ActionType.RAISE || action.type() == ActionType.ALL_IN)) {
            wasPreflopAggressor = true;
        }
    }
}