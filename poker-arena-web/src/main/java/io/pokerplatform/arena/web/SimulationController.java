package io.pokerplatform.arena.web;

import com.sun.net.httpserver.HttpExchange;
import io.pokerplatform.arena.json.MiniJson;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.repository.SimulationRepository;
import io.pokerplatform.arena.simulation.SimulationService;

import java.io.IOException;
import java.util.Map;

/**
 * REST endpoints for launching arena simulations and querying run history (`/api/simulations`).
 */
public final class SimulationController {
    private final SimulationService simulationService;
    private final SimulationRepository simulationRepository;

    public SimulationController(
            SimulationService simulationService,
            SimulationRepository simulationRepository
    ) {
        this.simulationService = simulationService;
        this.simulationRepository = simulationRepository;
    }

    public void handle(HttpExchange ex) throws IOException {
        HttpSupport.handle(ex, () -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();

            if ("/api/simulations/run".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = HttpSupport.readJsonBody(ex);
                SimulationRequest req = new SimulationRequest(
                        MiniJson.str(body, "mode", "CASH"),
                        MiniJson.strList(body, "botIds"),
                        MiniJson.lng(body, "smallBlind", 10),
                        MiniJson.lng(body, "bigBlind", 20),
                        MiniJson.lng(body, "startingStack", 2000),
                        MiniJson.lng(body, "buyIn", 1000),
                        MiniJson.bool(body, "autoRebuy", true),
                        MiniJson.bool(body, "useBotBankroll", false),
                        MiniJson.integer(body, "handCount", 1000),
                        MiniJson.integer(body, "tournamentCount", 25),
                        MiniJson.str(body, "blindSpeed", "TURBO"),
                        MiniJson.integer(body, "handsPerLevel", 8),
                        MiniJson.lng(body, "seed", 0)
                );
                HttpSupport.sendJson(ex, 200, simulationService.run(req));
                return;
            }

            if ("/api/simulations".equals(path) && "GET".equals(method)) {
                HttpSupport.sendJson(ex, 200, simulationRepository.listAll());
                return;
            }

            if (path.startsWith("/api/simulations/") && "GET".equals(method)) {
                String id = path.substring("/api/simulations/".length());
                SimulationSummary sim = simulationRepository.findById(id);
                if (sim == null) {
                    HttpSupport.sendJson(ex, 404, Map.of("error", "Simulation not found: " + id));
                } else {
                    HttpSupport.sendJson(ex, 200, sim);
                }
                return;
            }

            HttpSupport.sendJson(ex, 405, Map.of("error", "Method not allowed"));
        });
    }
}