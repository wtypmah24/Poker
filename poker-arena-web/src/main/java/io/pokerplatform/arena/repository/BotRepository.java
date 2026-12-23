package io.pokerplatform.arena.repository;

import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.nn.ActorCriticNetwork;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe repository for arena bots, their bankrolls, and attached neural networks.
 */
public final class BotRepository {
    private final Map<String, BotProfile> bots = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, ActorCriticNetwork> neuralNetworks = new ConcurrentHashMap<>();
    private final AtomicInteger botSeq = new AtomicInteger(1);

    public BotRepository() {
        createBot("Atlas [TAG]", "TAG", 15000, 0.65, 0.72, 0.10);
        createBot("Nova [LAG]", "LAG", 15000, 0.35, 0.80, 0.25);
        createBot("Vega [BALANCED]", "BALANCED", 15000, 0.50, 0.62, 0.16);
        createBot("Rando [RANDOM]", "RANDOM", 15000, 0.50, 0.50, 0.50);
    }

    public int count() {
        return bots.size();
    }

    public List<BotView> listAll() {
        synchronized (bots) {
            return bots.values().stream().map(BotProfile::toView).toList();
        }
    }

    public BotProfile findById(String id) {
        return bots.get(id);
    }

    public ActorCriticNetwork findNeuralNetwork(String botId) {
        return neuralNetworks.get(botId);
    }

    public BotView createBot(
            String name,
            String type,
            long bankroll,
            double tightness,
            double aggression,
            double bluffFrequency
    ) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Bot name cannot be empty.");
        }
        if (bankroll < 0) {
            throw new IllegalArgumentException("Starting bankroll cannot be negative.");
        }
        String normalizedType = (type == null || type.isBlank()) ? "BALANCED" : type.trim().toUpperCase();
        String id = "bot-" + botSeq.getAndIncrement();
        BotProfile profile = new BotProfile(
                id, name.trim(), normalizedType, bankroll, tightness, aggression, bluffFrequency
        );
        bots.put(id, profile);
        return profile.toView();
    }

    public BotView registerNeuralBot(String name, long bankroll, ActorCriticNetwork network) {
        String id = "bot-" + botSeq.getAndIncrement();
        String safeName = (name == null || name.isBlank()) ? ("Neural-" + id) : name.trim();
        BotProfile profile = new BotProfile(id, safeName, "NEURAL", Math.max(0L, bankroll), 0.5, 0.5, 0.2);
        neuralNetworks.put(id, network.copySnapshot());
        bots.put(id, profile);
        return profile.toView();
    }

    public BotView addBankroll(String botId, long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Deposit amount must be positive.");
        }
        BotProfile bot = bots.get(botId);
        if (bot == null) {
            throw new IllegalArgumentException("Bot not found: " + botId);
        }
        bot.addBankroll(amount);
        return bot.toView();
    }

    public boolean deleteById(String botId) {
        neuralNetworks.remove(botId);
        return bots.remove(botId) != null;
    }
}