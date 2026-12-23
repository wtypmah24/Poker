package io.pokerplatform.arena;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.pokerplatform.arena.json.MiniJson;
import io.pokerplatform.arena.model.ArenaModels.BotTypeInfo;
import io.pokerplatform.arena.model.ArenaModels.BotView;
import io.pokerplatform.arena.model.ArenaModels.SimulationRequest;
import io.pokerplatform.arena.model.ArenaModels.SimulationSummary;
import io.pokerplatform.arena.service.ArenaStore;
import io.pokerplatform.arena.service.SimulationService;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.arena.service.TrainingService;
import io.pokerplatform.nn.TrainingModels.DatasetFilter;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Точка входа для локального запуска AI Arena веб-интерфейса на http://localhost:8090.
 */
public final class ArenaWebApplication {
    private static final int DEFAULT_PORT = 8090;

    private final ArenaStore store = new ArenaStore();
    private final SimulationService simulationService = new SimulationService(store);
    private final TrainingService trainingService = new TrainingService(store);

    public static void main(String[] args) throws IOException {
        int port = resolvePort(args);
        ArenaWebApplication app = new ArenaWebApplication();
        app.start(port);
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

        server.createContext("/api/training", this::handleTraining);

        server.createContext("/api/health", this::handleHealth);
        server.createContext("/api/bot-types", this::handleBotTypes);
        server.createContext("/api/bots", this::handleBots);
        server.createContext("/api/simulations", this::handleSimulations);
        server.createContext("/", this::handleStatic);

        server.start();
        System.out.println("====================================================");
        System.out.println("  Poker AI Arena запущена: http://localhost:" + port);
        System.out.println("====================================================");
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        sendJson(ex, 200, Map.of("status", "ok", "botsCount", store.listBots().size()));
    }

    private void handleBotTypes(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        List<BotTypeInfo> list = new ArrayList<>();
        for (BotRegistry.BotDescriptor d : BotRegistry.catalog()) {
            list.add(new BotTypeInfo(d.type(), d.label(), d.style(), d.description()));
        }
        list.add(new BotTypeInfo(
                "CUSTOM",
                "Custom Tuned Bot",
                "CUSTOM",
                "Пользовательский бот с настраиваемой тайтовостью, агрессией и частотой блефа."
        ));
        sendJson(ex, 200, list);
    }

    private void handleBots(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();

        try {
            if ("/api/bots".equals(path)) {
                if ("GET".equals(method)) {
                    sendJson(ex, 200, store.listBots());
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = MiniJson.parseObject(readBody(ex));
                    BotView created = store.createBot(
                            MiniJson.str(body, "name", "Bot"),
                            MiniJson.str(body, "type", "BALANCED"),
                            MiniJson.lng(body, "bankroll", 10000),
                            MiniJson.dbl(body, "tightness", 0.50),
                            MiniJson.dbl(body, "aggression", 0.60),
                            MiniJson.dbl(body, "bluffFrequency", 0.15)
                    );
                    sendJson(ex, 201, created);
                    return;
                }
            }

            // /api/bots/{id}/bankroll
            if (path.startsWith("/api/bots/") && path.endsWith("/bankroll") && "POST".equals(method)) {
                String botId = path.substring("/api/bots/".length(), path.length() - "/bankroll".length());
                Map<String, Object> body = MiniJson.parseObject(readBody(ex));
                long amount = MiniJson.lng(body, "amount", 0);
                BotView updated = store.addBankroll(botId, amount);
                sendJson(ex, 200, updated);
                return;
            }

            // /api/bots/{id}
            if (path.startsWith("/api/bots/") && "DELETE".equals(method)) {
                String botId = path.substring("/api/bots/".length());
                boolean removed = store.deleteBot(botId);
                if (removed) {
                    sendJson(ex, 200, Map.of("deleted", botId));
                } else {
                    sendJson(ex, 404, Map.of("error", "Бот не найден"));
                }
                return;
            }

            sendJson(ex, 405, Map.of("error", "Method not allowed"));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            sendJson(ex, 500, Map.of("error", e.getMessage() == null ? "Internal error" : e.getMessage()));
        }
    }

    private void handleSimulations(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();

        try {
            if ("/api/simulations/run".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = MiniJson.parseObject(readBody(ex));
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
                SimulationSummary summary = simulationService.run(req);
                sendJson(ex, 200, summary);
                return;
            }

            if ("/api/simulations".equals(path) && "GET".equals(method)) {
                sendJson(ex, 200, store.listSimulations());
                return;
            }

            if (path.startsWith("/api/simulations/") && "GET".equals(method)) {
                String id = path.substring("/api/simulations/".length());
                SimulationSummary sim = store.getSimulation(id);
                if (sim == null) {
                    sendJson(ex, 404, Map.of("error", "Симуляция не найдена"));
                } else {
                    sendJson(ex, 200, sim);
                }
                return;
            }

            sendJson(ex, 405, Map.of("error", "Method not allowed"));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            sendJson(ex, 500, Map.of("error", e.getMessage() == null ? "Simulation error" : e.getMessage()));
        }
    }

    private void handleStatic(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        if ("/".equals(path) || path.isBlank()) {
            path = "/index.html";
        }

        // Защита от path traversal
        if (path.contains("..")) {
            sendBytes(ex, 403, "text/plain", "Forbidden".getBytes(StandardCharsets.UTF_8));
            return;
        }

        String resourcePath = "/public" + path;
        try (InputStream is = ArenaWebApplication.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                sendBytes(ex, 404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            byte[] bytes = is.readAllBytes();
            sendBytes(ex, 200, contentType(path), bytes);
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=UTF-8";
        if (path.endsWith(".css")) return "text/css; charset=UTF-8";
        if (path.endsWith(".js")) return "application/javascript; charset=UTF-8";
        if (path.endsWith(".json")) return "application/json; charset=UTF-8";
        return "application/octet-stream";
    }

    private static boolean handleCorsPreflight(HttpExchange ex) throws IOException {
        addCorsHeaders(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    private static void addCorsHeaders(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }

    private static String readBody(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = MiniJson.toJson(payload).getBytes(StandardCharsets.UTF_8);
        sendBytes(ex, status, "application/json; charset=UTF-8", bytes);
    }

    private static void sendBytes(HttpExchange ex, int status, String contentType, byte[] bytes) throws IOException {
        addCorsHeaders(ex);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void handleTraining(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();

        try {
            if ("/api/training/metadata".equals(path) && "GET".equals(method)) {
                sendJson(ex, 200, trainingService.getMetadata());
                return;
            }
            if ("/api/training/last-config".equals(path) && "GET".equals(method)) {
                TrainingConfig last = trainingService.getLastConfig();
                sendJson(ex, 200, last == null ? Map.of() : last);
                return;
            }
            if ("/api/training/status".equals(path) && "GET".equals(method)) {
                sendJson(ex, 200, trainingService.getProgress());
                return;
            }
            if ("/api/training/models".equals(path) && "GET".equals(method)) {
                sendJson(ex, 200, trainingService.listSavedModels());
                return;
            }
            if ("/api/training/datasets".equals(path) && "GET".equals(method)) {
                sendJson(ex, 200, store.listDatasets());
                return;
            }
            if ("/api/training/datasets/preview".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = MiniJson.parseObject(readBody(ex));
                sendJson(ex, 200, store.previewDataset(parseDatasetFilter(body)));
                return;
            }
            if ("/api/training/datasets/generate".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = MiniJson.parseObject(readBody(ex));
                List<String> botIds = MiniJson.strList(body, "botIds");
                if (botIds.isEmpty()) {
                    botIds = store.listBots().stream().limit(6).map(BotView::id).toList();
                }
                SimulationRequest req = new SimulationRequest(
                        MiniJson.str(body, "mode", "CASH"),
                        botIds,
                        MiniJson.lng(body, "smallBlind", 10),
                        MiniJson.lng(body, "bigBlind", 20),
                        MiniJson.lng(body, "startingStack", 2000),
                        MiniJson.lng(body, "buyIn", 1000),
                        MiniJson.bool(body, "autoRebuy", true),
                        false,
                        Math.clamp(MiniJson.integer(body, "handCount", 300), 10, 5000),
                        Math.clamp(MiniJson.integer(body, "tournamentCount", 5), 1, 50),
                        MiniJson.str(body, "blindSpeed", "TURBO"),
                        MiniJson.integer(body, "handsPerLevel", 8),
                        MiniJson.lng(body, "seed", 0)
                );
                SimulationSummary summary = simulationService.run(req);
                sendJson(ex, 201, Map.of(
                        "simulationId", summary.simulationId(),
                        "handsPlayed", summary.totalHandsPlayed(),
                        "datasets", store.listDatasets()
                ));
                return;
            }
            if (path.startsWith("/api/training/datasets/") && "DELETE".equals(method)) {
                String id = path.substring("/api/training/datasets/".length());
                if (store.deleteDataset(id)) {
                    sendJson(ex, 200, Map.of("deleted", id));
                } else {
                    sendJson(ex, 404, Map.of("error", "Dataset not found: " + id));
                }
                return;
            }
            if ("/api/training/start".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = MiniJson.parseObject(readBody(ex));
                TrainingConfig cfg = parseTrainingConfig(body);
                sendJson(ex, 200, trainingService.startTraining(cfg));
                return;
            }
            if ("/api/training/stop".equals(path) && "POST".equals(method)) {
                sendJson(ex, 200, trainingService.stopTraining());
                return;
            }
            if ("/api/training/load".equals(path) && "POST".equals(method)) {
                Map<String, Object> body = MiniJson.parseObject(readBody(ex));
                BotView loaded = trainingService.loadModelIntoArena(
                        MiniJson.str(body, "fileName", ""),
                        MiniJson.str(body, "botName", ""),
                        MiniJson.lng(body, "bankroll", 15000)
                );
                sendJson(ex, 200, loaded);
                return;
            }
            sendJson(ex, 405, Map.of("error", "Method not allowed"));
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            sendJson(ex, 500, Map.of("error", e.getMessage() == null ? "Training error" : e.getMessage()));
        }
    }

    private static TrainingConfig parseTrainingConfig(Map<String, Object> body) {
        double lr = MiniJson.dbl(body, "learningRate", 0.0008);
        Map<String, Object> teacherMap = MiniJson.obj(body, "warmupTeacher");
        Map<String, Object> filterMap = MiniJson.obj(body, "datasetFilter");
        return new TrainingConfig(
                MiniJson.str(body, "modelName", "AlphaHoldem-v1"),
                MiniJson.integer(body, "tableSize", 2),
                MiniJson.integer(body, "hidden1", 128),
                MiniJson.integer(body, "hidden2", 64),
                MiniJson.integer(body, "stage1Hands", 4000),
                MiniJson.integer(body, "stage2Hands", 6000),
                lr,
                MiniJson.dbl(body, "entropyCoef", 0.015),
                MiniJson.integer(body, "evalInterval", 500),
                MiniJson.integer(body, "evalHands", 200),
                MiniJson.str(body, "stage1Opponent", "ADAPTIVE_LEAGUE"),
                MiniJson.bool(body, "imitationWarmup", true),
                MiniJson.lng(body, "seed", 0),
                MiniJson.lng(body, "smallBlind", 10),
                MiniJson.lng(body, "bigBlind", 20),
                MiniJson.lng(body, "startingStack", 2000),
                MiniJson.integer(body, "sessionLength", 150),
                MiniJson.bool(body, "allowDeepAllIn", false),
                MiniJson.str(body, "baseModelFile", null),
                MiniJson.strList(body, "featureGroups"),
                parseOpponentSpecs(MiniJson.objList(body, "selectedOpponents")),
                parseOpponentSpecs(MiniJson.objList(body, "evalOpponents")),
                teacherMap == null ? null : parseOpponentSpec(teacherMap),
                MiniJson.dbl(body, "warmupRatio", 0.33),
                MiniJson.dbl(body, "warmupTemp", 0.70),
                MiniJson.dbl(body, "tempStart", 0.85),
                MiniJson.dbl(body, "tempEnd", 0.50),
                MiniJson.integer(body, "trainMcTrials", 64),
                MiniJson.dbl(body, "selfPlaySnapshotProb", 0.40),
                MiniJson.integer(body, "selfPlayPoolSize", 6),
                MiniJson.integer(body, "selfPlaySnapshotInterval", 0),
                MiniJson.dbl(body, "selfPlayTemp", 0.55),
                MiniJson.dbl(body, "actorLrScale", 0.25),
                MiniJson.dbl(body, "criticLrScale", 2.0),
                MiniJson.dbl(body, "lrDecayFactor", 0.35),
                MiniJson.dbl(body, "weightDecay", 1e-4),
                MiniJson.dbl(body, "policyWeightDecay", 0.003),
                MiniJson.dbl(body, "actorGradClip", 1.0),
                MiniJson.dbl(body, "criticGradClip", 2.0),
                MiniJson.bool(body, "useKlAnchor", true),
                MiniJson.dbl(body, "klCoef", 0.16),
                MiniJson.integer(body, "onlineBatchHands", 32),
                MiniJson.integer(body, "warmupBatchHands", 16),
                MiniJson.dbl(body, "warmupLrMultiplier", 2.0),
                MiniJson.dbl(body, "warmupEntropyCoef", 0.01),
                MiniJson.dbl(body, "rewardScaleBb", 10.0),
                MiniJson.dbl(body, "rewardClip", 5.0),
                MiniJson.str(body, "trainingMode", "ONLINE_RL"),
                MiniJson.str(body, "offlineAlgorithm", "SUPERVISED_BC"),
                MiniJson.integer(body, "datasetEpochs", 3),
                MiniJson.integer(body, "datasetBatchSize", 64),
                MiniJson.dbl(body, "datasetLearningRate", lr),
                filterMap == null ? DatasetFilter.empty() : parseDatasetFilter(filterMap),
                MiniJson.integer(body, "evalBlockLength", 40),
                MiniJson.dbl(body, "evalTemp", 0.55),
                MiniJson.integer(body, "evalMcTrials", 90),
                MiniJson.bool(body, "gateByVpip", true),
                MiniJson.dbl(body, "vpipMin", 12.0),
                MiniJson.dbl(body, "vpipMax", 32.0),
                MiniJson.bool(body, "autoRegisterBot", true),
                MiniJson.lng(body, "registeredBankroll", 15000)
        );
    }

    private static List<OpponentSpec> parseOpponentSpecs(List<Map<String, Object>> list) {
        if (list == null || list.isEmpty()) return List.of();
        List<OpponentSpec> out = new ArrayList<>(list.size());
        for (Map<String, Object> m : list) {
            out.add(parseOpponentSpec(m));
        }
        return out;
    }

    private static OpponentSpec parseOpponentSpec(Map<String, Object> m) {
        return new OpponentSpec(
                MiniJson.str(m, "id", ""),
                MiniJson.str(m, "name", ""),
                MiniJson.str(m, "source", "BUILTIN"),
                MiniJson.str(m, "type", "GTO_MATH"),
                MiniJson.dbl(m, "weight", 1.0),
                MiniJson.str(m, "modelFile", null)
        );
    }

    private static DatasetFilter parseDatasetFilter(Map<String, Object> m) {
        return new DatasetFilter(
                MiniJson.strList(m, "datasetIds"),
                MiniJson.strList(m, "playerNames"),
                MiniJson.strList(m, "phases"),
                MiniJson.bool(m, "showdownOnly", false),
                MiniJson.bool(m, "winnersOnly", false),
                MiniJson.dbl(m, "minPotBb", 0.0)
        );
    }
}