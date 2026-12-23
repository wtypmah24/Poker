package io.pokerplatform.arena.bot;

import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.nn.ActorCriticNetwork;
import io.pokerplatform.nn.NeuralPokerBot;

/**
 * Instantiates {@link PokerBot} strategies from arena {@link BotProfile}s.
 */
public final class BotFactory {
    private final BotRepository botRepository;

    public BotFactory(BotRepository botRepository) {
        this.botRepository = botRepository;
    }

    public PokerBot create(BotProfile profile, long seed) {
        return create(
                profile.id(),
                profile.name(),
                profile.type(),
                profile.tightness(),
                profile.aggression(),
                profile.bluffFrequency(),
                seed
        );
    }

    public PokerBot create(
            String id,
            String name,
            String type,
            double tightness,
            double aggression,
            double bluffFrequency,
            long seed
    ) {
        if ("NEURAL".equalsIgnoreCase(type)) {
            ActorCriticNetwork net = botRepository.findNeuralNetwork(id);
            if (net != null) {
                float temp = net.inputDim >= 46 ? 0.55f : 0.25f;
                return new NeuralPokerBot(id, name, net, temp, seed);
            }
            return BotRegistry.create("NEURAL", id, name, seed);
        }
        if ("CUSTOM".equalsIgnoreCase(type)) {
            return new ConfigurableBot(id, name, tightness, aggression, bluffFrequency, seed);
        }
        return BotRegistry.create(type, id, name, seed);
    }
}