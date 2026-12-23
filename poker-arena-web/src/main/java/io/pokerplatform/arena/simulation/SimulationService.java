package io.pokerplatform.arena.simulation;

import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.model.BotProfile;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.repository.SimulationRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * Coordinates Cash Game and Sit & Go tournament simulations and persists results and training logs.
 */
public final class SimulationService {
    private final BotRepository botRepository;
    private final SimulationRepository simulationRepository;
    private final CashGameRunner cashGameRunner;
    private final SitAndGoRunner sitAndGoRunner;

    public SimulationService(
            BotRepository botRepository,
            SimulationRepository simulationRepository,
            DatasetRepository datasetRepository,
            BotFactory botFactory
    ) {
        this.botRepository = botRepository;
        this.simulationRepository = simulationRepository;
        this.cashGameRunner = new CashGameRunner(botFactory, datasetRepository);
        this.sitAndGoRunner = new SitAndGoRunner(botRepository, botFactory, datasetRepository);
    }

    public SimulationSummary run(SimulationRequest req) {
        if (req.botIds() == null || req.botIds().size() < 2 || req.botIds().size() > 10) {
            throw new IllegalArgumentException("Select between 2 and 10 bots to run an arena simulation.");
        }

        List<BotProfile> profiles = new ArrayList<>(req.botIds().size());
        for (String botId : req.botIds()) {
            BotProfile p = botRepository.findById(botId);
            if (p == null) {
                throw new IllegalArgumentException("Bot not found: " + botId);
            }
            profiles.add(p);
        }

        long seed = req.seed() == 0 ? System.currentTimeMillis() : req.seed();
        String mode = req.mode() == null ? "CASH" : req.mode().trim().toUpperCase();
        String simId = simulationRepository.nextId();

        SimulationSummary summary = switch (mode) {
            case "SNG", "SIT_AND_GO" -> sitAndGoRunner.run(simId, req, profiles, seed);
            case "CASH" -> cashGameRunner.run(simId, req, profiles, seed);
            default -> throw new IllegalArgumentException("Unknown arena mode: " + mode);
        };

        simulationRepository.save(summary);
        return summary;
    }
}