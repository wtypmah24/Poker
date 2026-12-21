package io.pokerplatform.nn;

import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.List;
import java.util.Random;

/**
 * Покерный бот на базе ActorCriticNetwork.
 * Работает как в обычной Арене (Cash / SNG), так и с записью траекторий при обучении.
 */
public final class NeuralPokerBot implements PokerBot {
    public record DecisionStep(ActorCriticNetwork.ForwardPass forward, int actionBucket) {
    }

    private final String id;
    private final String name;
    private final ActorCriticNetwork network;
    private final float temperature;
    private final Random random;

    public NeuralPokerBot(String id, String name, ActorCriticNetwork network, float temperature, long seed) {
        this.id = id;
        this.name = name;
        this.network = network;
        this.temperature = temperature;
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

    @Override
    public PlayerAction decide(PlayerView view) {
        float[] features = FeatureExtractor.extract(view);
        boolean[] mask = FeatureExtractor.legalActionMask(view);
        ActorCriticNetwork.ForwardPass fp = network.forward(features, mask, temperature);
        int bucket = ActorCriticNetwork.sampleAction(fp.probs(), mask, random);
        return FeatureExtractor.toPlayerAction(id, bucket, view);
    }

    public PlayerAction decideAndRecord(PlayerView view, List<DecisionStep> trajectory) {
        float[] features = FeatureExtractor.extract(view);
        boolean[] mask = FeatureExtractor.legalActionMask(view);
        ActorCriticNetwork.ForwardPass fp = network.forward(features, mask, temperature);
        int bucket = ActorCriticNetwork.sampleAction(fp.probs(), mask, random);
        if (trajectory != null) {
            trajectory.add(new DecisionStep(fp, bucket));
        }
        return FeatureExtractor.toPlayerAction(id, bucket, view);
    }
}