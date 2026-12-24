package io.pokerplatform.nn;

import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.GtoMathBot;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.bots.RuleBasedBot;
import io.pokerplatform.nn.NeuralTrainer.OpponentFactory;
import io.pokerplatform.nn.TrainingModels.OpponentSpec;
import io.pokerplatform.nn.TrainingModels.TrainingConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

/**
 * Resolves opponent bots, weighted mixes, warmup teachers, and preset training leagues.
 */
final class OpponentResolver {
    private OpponentResolver() {
    }

    static PokerBot createTrainingOpponent(
            TrainingConfig cfg,
            OpponentFactory oppFactory,
            String oppId,
            int sessionIdx,
            int seat,
            ActorCriticNetwork v2TrapperAnchor,
            Random rng
    ) {
        if (cfg.selectedOpponents() != null && !cfg.selectedOpponents().isEmpty()) {
            OpponentSpec chosen = pickWeighted(cfg.selectedOpponents(), rng);
            return oppFactory.create(chosen, oppId, rng.nextLong());
        }
        return createLeagueOpponent(cfg.stage1Opponent(), oppId, sessionIdx, seat, v2TrapperAnchor, rng.nextLong());
    }

    static PokerBot createWarmupTeacher(TrainingConfig cfg, OpponentFactory oppFactory, long seed) {
        if (cfg.warmupTeacher() != null) {
            return oppFactory.create(cfg.warmupTeacher(), "nn-learner", seed);
        }
        return new GtoMathBot("nn-learner", "GtoTeacher", seed);
    }

    static OpponentSpec pickWeighted(List<OpponentSpec> specs, Random rng) {
        double total = 0.0;
        for (OpponentSpec s : specs) {
            total += Math.max(0.1, s.weight());
        }
        double r = rng.nextDouble() * total;
        double acc = 0.0;
        for (OpponentSpec s : specs) {
            acc += Math.max(0.1, s.weight());
            if (r <= acc) return s;
        }
        return specs.getLast();
    }

    static PokerBot defaultCreateOpponent(OpponentSpec spec, String playerId, long seed) {
        String source = spec.source();
        String type = spec.type();
        if ("ARCHETYPE".equals(source)) {
            return switch (type) {
                case "CALLING_STATION" -> ArchetypeBots.callingStation(playerId, spec.name(), seed);
                case "NIT" -> ArchetypeBots.nit(playerId, spec.name(), seed);
                case "MANIAC" -> ArchetypeBots.maniac(playerId, spec.name(), seed);
                case "LIMP_TRAPPER" -> ArchetypeBots.limpTrapper(playerId, spec.name(), seed);
                default -> BotRegistry.create("BALANCED", playerId, spec.name(), seed);
            };
        }
        if ("MODEL".equals(source) && spec.modelFile() != null && !spec.modelFile().isBlank()) {
            try {
                Path p = Path.of("models", spec.modelFile());
                if (Files.isRegularFile(p)) {
                    ActorCriticNetwork net = ActorCriticNetwork.load(p);
                    return BotRegistry.createNeural(playerId, spec.name(), net, 0.45f, seed);
                }
            } catch (Exception ignored) {
                // Fall through to registry default
            }
        }
        return BotRegistry.create(type, playerId, spec.name(), seed);
    }

    static ActorCriticNetwork tryLoadV2Model() {
        Path p = Path.of("models", "AlphaHoldem-v2.nn");
        if (Files.isRegularFile(p)) {
            try {
                return ActorCriticNetwork.load(p);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static PokerBot createLeagueOpponent(
            String oppType,
            String oppId,
            int sessionIdx,
            int seat,
            ActorCriticNetwork v2TrapperAnchor,
            long seed
    ) {
        String key = (oppType == null || oppType.isBlank()) ? "ADAPTIVE_LEAGUE" : oppType.toUpperCase();
        return switch (key) {
            case "ADAPTIVE_LEAGUE" -> createAdaptiveLeagueSeat(oppId, sessionIdx, seat, v2TrapperAnchor, seed);
            case "MIXED_PRO" -> switch (seat % 4) {
                case 0, 1 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                case 2 -> new RuleBasedBot(oppId, "Opp-LAG", RuleBasedBot.Profile.LAG, seed);
                default -> new RuleBasedBot(oppId, "Opp-TAG", RuleBasedBot.Profile.TAG, seed);
            };
            case "MIXED" -> switch (seat % 3) {
                case 0 -> new RuleBasedBot(oppId, "Opp-TAG", RuleBasedBot.Profile.TAG, seed);
                case 1 -> new RuleBasedBot(oppId, "Opp-BAL", RuleBasedBot.Profile.BALANCED, seed);
                default -> new RuleBasedBot(oppId, "Opp-LAG", RuleBasedBot.Profile.LAG, seed);
            };
            case "CALLING_STATION" -> ArchetypeBots.callingStation(oppId, "Opp-Station", seed);
            case "NIT" -> ArchetypeBots.nit(oppId, "Opp-Nit", seed);
            case "MANIAC" -> ArchetypeBots.maniac(oppId, "Opp-Maniac", seed);
            case "LIMP_TRAPPER" -> ArchetypeBots.limpTrapper(oppId, "Opp-Trapper", seed);
            default -> BotRegistry.create(key, oppId, "Opp-" + key, seed);
        };
    }

    private static PokerBot createAdaptiveLeagueSeat(
            String oppId, int sessionIdx, int seat, ActorCriticNetwork v2TrapperAnchor, long seed
    ) {
        int theme = sessionIdx % 4;
        return switch (theme) {
            case 0, 1 -> new GtoMathBot(oppId, "Opp-GTO", seed);
            case 2 -> (seat == 1 || seat == 3)
                    ? ((v2TrapperAnchor != null)
                    ? new NeuralPokerBot(oppId, "Opp-V2", v2TrapperAnchor, 0.25f, 0, seed)
                    : ArchetypeBots.limpTrapper(oppId, "Opp-Trapper", seed))
                    : new GtoMathBot(oppId, "Opp-GTO", seed);
            default -> switch (seat % 4) {
                case 0 -> new GtoMathBot(oppId, "Opp-GTO", seed);
                case 1 -> ArchetypeBots.callingStation(oppId, "Opp-Station", seed);
                case 2 -> ArchetypeBots.nit(oppId, "Opp-Nit", seed);
                default -> ArchetypeBots.maniac(oppId, "Opp-Maniac", seed);
            };
        };
    }
}