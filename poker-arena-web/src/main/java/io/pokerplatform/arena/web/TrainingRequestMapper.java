package io.pokerplatform.arena.web;

import io.pokerplatform.arena.json.MiniJson;
import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.arena.model.SimulationRequest;
import io.pokerplatform.nn.TrainingModels.DatasetFilter;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Maps JSON request payloads into strongly-typed training and dataset DTOs.
 */
final class TrainingRequestMapper {
    private TrainingRequestMapper() {
    }

    static TrainingConfig toTrainingConfig(Map<String, Object> body) {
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
                filterMap == null ? DatasetFilter.empty() : toDatasetFilter(filterMap),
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

    static DatasetFilter toDatasetFilter(Map<String, Object> m) {
        return new DatasetFilter(
                MiniJson.strList(m, "datasetIds"),
                MiniJson.strList(m, "playerNames"),
                MiniJson.strList(m, "phases"),
                MiniJson.bool(m, "showdownOnly", false),
                MiniJson.bool(m, "winnersOnly", false),
                MiniJson.dbl(m, "minPotBb", 0.0)
        );
    }

    static SimulationRequest toDatasetGenerationRequest(Map<String, Object> body, List<BotView> fallbackBots) {
        List<String> botIds = MiniJson.strList(body, "botIds");
        if (botIds.isEmpty()) {
            botIds = fallbackBots.stream().limit(6).map(BotView::id).toList();
        }
        return new SimulationRequest(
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
    }

    private static List<OpponentSpec> parseOpponentSpecs(List<Map<String, Object>> list) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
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
}