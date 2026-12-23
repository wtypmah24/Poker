package io.pokerplatform.arena.training;

import io.pokerplatform.arena.bot.ConfigurableBot;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralPokerBot;
import io.pokerplatform.nn.NeuralTrainer;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves {@link OpponentSpec} descriptors into {@link PokerBot} instances during NN training.
 */
final class TrainingOpponentFactory implements NeuralTrainer.OpponentFactory {
    private final BotRepository botRepository;
    private final ModelRepository modelRepository;
    private final Map<String, ActorCriticNetwork> modelCache = new ConcurrentHashMap<>();

    TrainingOpponentFactory(BotRepository botRepository, ModelRepository modelRepository) {
        this.botRepository = botRepository;
        this.modelRepository = modelRepository;
    }

    @Override
    public PokerBot create(OpponentSpec spec, String playerId, long seed) {
        String source = spec.source();
        if ("ARENA".equals(source)) {
            return createArenaOpponent(spec, playerId, seed);
        }
        if ("MODEL".equals(source) && spec.modelFile() != null && !spec.modelFile().isBlank()) {
            return createModelOpponent(spec, playerId, seed);
        }
        return NeuralTrainer.defaultCreateOpponent(spec, playerId, seed);
    }

    private PokerBot createArenaOpponent(OpponentSpec spec, String playerId, long seed) {
        BotProfile bp = botRepository.findById(spec.id());
        if (bp == null) {
            return BotRegistry.create("BALANCED", playerId, spec.name(), seed);
        }
        if ("NEURAL".equalsIgnoreCase(bp.type())) {
            ActorCriticNetwork net = botRepository.findNeuralNetwork(bp.id());
            if (net != null) {
                float temp = net.inputDim >= 46 ? 0.50f : 0.25f;
                return new NeuralPokerBot(playerId, bp.name(), net, temp, seed);
            }
            return BotRegistry.create("NEURAL", playerId, bp.name(), seed);
        }
        if ("CUSTOM".equalsIgnoreCase(bp.type())) {
            return new ConfigurableBot(
                    playerId, bp.name(),
                    bp.tightness(), bp.aggression(), bp.bluffFrequency(), seed
            );
        }
        return BotRegistry.create(bp.type(), playerId, bp.name(), seed);
    }

    private PokerBot createModelOpponent(OpponentSpec spec, String playerId, long seed) {
        ActorCriticNetwork net = modelCache.computeIfAbsent(spec.modelFile(), fn -> {
            try {
                return modelRepository.loadSafe(fn);
            } catch (IOException e) {
                return null;
            }
        });
        if (net != null) {
            float temp = net.inputDim >= 46 ? 0.45f : 0.25f;
            return new NeuralPokerBot(playerId, spec.name(), net, temp, seed);
        }
        return BotRegistry.create("BALANCED", playerId, spec.name(), seed);
    }
}