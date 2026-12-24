package io.pokerplatform.arena.web;

import com.sun.net.httpserver.HttpExchange;
import io.pokerplatform.arena.json.MiniJson;
import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.arena.model.SimulationSummary;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.arena.repository.DatasetRepository;
import io.pokerplatform.arena.simulation.SimulationService;
import io.pokerplatform.arena.training.TrainingService;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.io.IOException;
import java.util.Map;

/**
 * REST endpoints for the AI Training Lab (`/api/training/**`).
 */
public final class TrainingController {
    private final TrainingService trainingService;
    private final SimulationService simulationService;
    private final DatasetRepository datasetRepository;
    private final BotRepository botRepository;

    public TrainingController(
            TrainingService trainingService,
            SimulationService simulationService,
            DatasetRepository datasetRepository,
            BotRepository botRepository
    ) {
        this.trainingService = trainingService;
        this.simulationService = simulationService;
        this.datasetRepository = datasetRepository;
        this.botRepository = botRepository;
    }

    public void handle(HttpExchange ex) throws IOException {
        HttpSupport.handle(ex, () -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();

            if ("/api/training/metadata".equals(path) && "GET".equals(method)) {
                HttpSupport.sendJson(ex, 200, trainingService.getMetadata());
                return;
            }
            if ("/api/training/last-config".equals(path) && "GET".equals(method)) {
                TrainingConfig last = trainingService.getLastConfig();
                HttpSupport.sendJson(ex, 200, last == null ? Map.of() : last);
                return;
            }
            if ("/api/training/status".equals(path) && "GET".equals(method)) {
                HttpSupport.sendJson(ex, 200, trainingService.getProgress());
                return;
            }
            if ("/api/training/models".equals(path) && "GET".equals(method)) {
                HttpSupport.sendJson(ex, 200, trainingService.listSavedModels());
                return;
            }
            if ("/api/training/datasets".equals(path) && "GET".equals(method)) {
                HttpSupport.sendJson(ex, 200, datasetRepository.listSummaries());
                return;
            }
            if ("/api/training/datasets/preview".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = HttpSupport.readJsonBody(ex);
                HttpSupport.sendJson(ex, 200, datasetRepository.preview(TrainingRequestMapper.toDatasetFilter(body)));
                return;
            }
            if ("/api/training/datasets/generate".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = HttpSupport.readJsonBody(ex);
                var req = TrainingRequestMapper.toDatasetGenerationRequest(body, botRepository.listAll());
                SimulationSummary summary = simulationService.run(req);
                HttpSupport.sendJson(ex, 201, Map.of(
                        "simulationId", summary.simulationId(),
                        "handsPlayed", summary.totalHandsPlayed(),
                        "datasets", datasetRepository.listSummaries()
                ));
                return;
            }
            if (path.startsWith("/api/training/datasets/") && "DELETE".equals(method)) {
                String id = path.substring("/api/training/datasets/".length());
                if (datasetRepository.deleteById(id)) {
                    HttpSupport.sendJson(ex, 200, Map.of("deleted", id));
                } else {
                    HttpSupport.sendJson(ex, 404, Map.of("error", "Dataset not found: " + id));
                }
                return;
            }
            if ("/api/training/start".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = HttpSupport.readJsonBody(ex);
                HttpSupport.sendJson(ex, 200, trainingService.startTraining(TrainingRequestMapper.toTrainingConfig(body)));
                return;
            }
            if ("/api/training/stop".equals(path) && "POST".equals(method)) {
                HttpSupport.sendJson(ex, 200, trainingService.stopTraining());
                return;
            }
            if ("/api/training/load".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = HttpSupport.readJsonBody(ex);
                BotView loaded = trainingService.loadModelIntoArena(
                        MiniJson.str(body, "fileName", ""),
                        MiniJson.str(body, "botName", ""),
                        MiniJson.lng(body, "bankroll", 15000)
                );
                HttpSupport.sendJson(ex, 200, loaded);
                return;
            }

            HttpSupport.sendJson(ex, 405, Map.of("error", "Method not allowed"));
        });
    }
}