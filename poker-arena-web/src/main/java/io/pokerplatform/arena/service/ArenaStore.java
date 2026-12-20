package io.pokerplatform.arena.service;

import io.pokerplatform.arena.model.ArenaModels.BotProfile;
import io.pokerplatform.arena.model.ArenaModels.BotView;
import io.pokerplatform.arena.model.ArenaModels.SimulationSummary;
import io.pokerplatform.nn.ActorCriticNetwork;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Потокобезопасное хранилище созданных ботов (включая нейросетевых), их банкроллов и истории симуляций.
 */
public final class ArenaStore {
    private final Map<String, BotProfile> bots = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, ActorCriticNetwork> neuralNetworks = Collections.synchronizedMap(new HashMap<>());
    private final List<SimulationSummary> history = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger botSeq = new AtomicInteger(1);
    private final AtomicInteger simSeq = new AtomicInteger(1);

    public ArenaStore() {
        createBot("Atlas [TAG]", "TAG", 15000, 0.65, 0.72, 0.10);
        createBot("Nova [LAG]", "LAG", 15000, 0.35, 0.80, 0.25);
        createBot("Vega [BALANCED]", "BALANCED", 15000, 0.50, 0.62, 0.16);
        createBot("Rando [RANDOM]", "RANDOM", 15000, 0.50, 0.50, 0.50);
    }

    public List<BotView> listBots() {
        synchronized (bots) {
            return bots.values().stream().map(BotProfile::toView).toList();
        }
    }

    public BotProfile getBot(String id) {
        return bots.get(id);
    }

    public ActorCriticNetwork getNeuralNetwork(String botId) {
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
            throw new IllegalArgumentException("Имя бота не может быть пустым");
        }
        if (bankroll < 0) {
            throw new IllegalArgumentException("Банкролл не может быть отрицательным");
        }
        String normalizedType = (type == null || type.isBlank()) ? "BALANCED" : type.trim().toUpperCase();
        String id = "bot-" + botSeq.getAndIncrement();
        BotProfile profile = new BotProfile(
                id,
                name.trim(),
                normalizedType,
                bankroll,
                tightness,
                aggression,
                bluffFrequency
        );
        bots.put(id, profile);
        return profile.toView();
    }

    public BotView registerNeuralBot(String name, long bankroll, ActorCriticNetwork network) {
        String id = "bot-" + botSeq.getAndIncrement();
        String safeName = (name == null || name.isBlank()) ? ("Neural-" + id) : name.trim();
        BotProfile profile = new BotProfile(id, safeName, "NEURAL", Math.max(0, bankroll), 0.5, 0.5, 0.2);
        neuralNetworks.put(id, network.copySnapshot());
        bots.put(id, profile);
        return profile.toView();
    }

    public BotView addBankroll(String botId, long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Сумма пополнения должна быть положительной");
        }
        BotProfile bot = bots.get(botId);
        if (bot == null) {
            throw new IllegalArgumentException("Бот не найден: " + botId);
        }
        bot.addBankroll(amount);
        return bot.toView();
    }

    public boolean deleteBot(String botId) {
        neuralNetworks.remove(botId);
        return bots.remove(botId) != null;
    }

    public String nextSimulationId() {
        return "sim-" + simSeq.getAndIncrement();
    }

    public void saveSimulation(SimulationSummary summary) {
        synchronized (history) {
            history.add(0, summary);
            if (history.size() > 30) {
                history.remove(history.size() - 1);
            }
        }
    }

    public List<SimulationSummary> listSimulations() {
        synchronized (history) {
            return List.copyOf(history);
        }
    }

    public SimulationSummary getSimulation(String id) {
        synchronized (history) {
            return history.stream()
                    .filter(s -> s.simulationId().equals(id))
                    .findFirst()
                    .orElse(null);
        }
    }
}