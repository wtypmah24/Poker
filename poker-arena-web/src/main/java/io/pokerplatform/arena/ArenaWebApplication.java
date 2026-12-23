package io.pokerplatform.arena;

import com.sun.net.httpserver.HttpServer;
import io.pokerplatform.arena.bot.BotFactory;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.repository.ModelRepository;
import io.pokerplatform.arena.repository.SimulationRepository;
import io.pokerplatform.arena.simulation.SimulationService;
import io.pokerplatform.arena.training.TrainingMetadataProvider;
import io.pokerplatform.arena.training.TrainingService;
import io.pokerplatform.arena.web.BotController;
import io.pokerplatform.arena.web.HttpSupport;
import io.pokerplatform.arena.web.SimulationController;
import io.pokerplatform.arena.web.StaticAssetHandler;
import io.pokerplatform.arena.web.TrainingController;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Bootstrapper and HTTP composition root for the Poker AI Arena web application.
 */
public final class ArenaWebApplication {
    private static final int DEFAULT_PORT = 8090;
    private static final Path MODELS_DIR = Path.of("models");

    private final BotRepository botRepository = new BotRepository();
    private final SimulationRepository simulationRepository = new SimulationRepository();
    private final DatasetRepository datasetRepository = new DatasetRepository();
    private final ModelRepository modelRepository = new ModelRepository(MODELS_DIR);

    private final BotFactory botFactory = new BotFactory(botRepository);
    private final SimulationService simulationService = new SimulationService(
            botRepository, simulationRepository, datasetRepository, botFactory
    );
    private final TrainingMetadataProvider metadataProvider = new TrainingMetadataProvider(
            botRepository, datasetRepository, modelRepository
    );
    private final TrainingService trainingService = new TrainingService(
            botRepository, datasetRepository, modelRepository, metadataProvider
    );

    public static void main(String[] args) throws IOException {
        int port = resolvePort(args);
        new ArenaWebApplication().start(port);
    }

    private static int resolvePort(String[] args) {
        String env = System.getenv("PORT");
        if (env != null && !env.isBlank()) {
            return Integer.parseInt(env.trim());
        }
        for (String arg : args) {
            if (arg.startsWith("--port=")) {
                return Integer.parseInt(arg.substring("--port=".length()));
            }
        }
        return DEFAULT_PORT;
    }

    public void start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));

        BotController botController = new BotController(botRepository);
        SimulationController simulationController = new SimulationController(simulationService, simulationRepository);
        TrainingController trainingController = new TrainingController(
                trainingService, simulationService, datasetRepository, botRepository
        );
        StaticAssetHandler staticHandler = new StaticAssetHandler("/public");

        server.createContext("/api/health", ex -> HttpSupport.handle(ex, () ->
                HttpSupport.sendJson(ex, 200, Map.of("status", "ok", "botsCount", botRepository.count()))
        ));
        server.createContext("/api/bot-types", botController::handleBotTypes);
        server.createContext("/api/bots", botController::handleBots);
        server.createContext("/api/simulations", simulationController::handle);
        server.createContext("/api/training", trainingController::handle);
        server.createContext("/", staticHandler);

        server.start();
        System.out.println("====================================================");
        System.out.println("  Poker AI Arena running at: http://localhost:" + port);
        System.out.println("====================================================");
    }
}