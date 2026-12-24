package io.pokerplatform.arena.bot;

import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;

/**
 * Thin arena adapter mapping {@link BotProfile} entities and stored neural networks to {@link BotRegistry}.
 */
public final class BotFactory {
    private final BotRepository botRepository;

    public BotFactory(BotRepository botRepository) {
        this.botRepository = botRepository;
    }

    public PokerBot create(BotProfile profile, long seed) {
        return createWithId(profile.id(), profile, seed);
    }

    public PokerBot createWithId(String targetPlayerId, BotProfile profile, long seed) {
        return BotRegistry.create(
                profile.type(),
                targetPlayerId,
                profile.name(),
                profile.tightness(),
                profile.aggression(),
                profile.bluffFrequency(),
                botRepository.findNeuralNetwork(profile.id()),
                seed
        );
    }
}