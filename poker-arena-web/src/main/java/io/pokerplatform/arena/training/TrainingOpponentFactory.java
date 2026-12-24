package io.pokerplatform.arena.training;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.nn.ActorCriticNetwork;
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
    private final BotFactory botFactory;
    private final Map<String, ActorCriticNetwork> modelCache = new ConcurrentHashMap<>();

    TrainingOpponentFactory(BotRepository botRepository, ModelRepository modelRepository) {
        this.botRepository = botRepository;
        this.modelRepository = modelRepository;
        this.botFactory = new BotFactory(botRepository);
    }

    @Override
    public PokerBot create(OpponentSpec spec, String playerId, long seed) {
        String source = spec.source();
        if ("ARENA".equals(source)) {
            BotProfile bp = botRepository.findById(spec.id());
            if (bp == null) {
                return BotRegistry.create("BALANCED", playerId, spec.name(), seed);
            }
            return botFactory.createWithId(playerId, bp, seed);
        }
        if ("MODEL".equals(source) && spec.modelFile() != null && !spec.modelFile().isBlank()) {
            ActorCriticNetwork net = modelCache.computeIfAbsent(spec.modelFile(), fn -> {
                try {
                    return modelRepository.loadSafe(fn);
                } catch (IOException e) {
                    return null;
                }
            });
            return net != null
                    ? BotRegistry.createNeural(playerId, spec.name(), net, 0.45f, seed)
                    : BotRegistry.create("BALANCED", playerId, spec.name(), seed);
        }
        return NeuralTrainer.defaultCreateOpponent(spec, playerId, seed);
    }
}