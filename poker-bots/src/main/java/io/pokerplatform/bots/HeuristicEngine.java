package io.pokerplatform.bots;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.view.PlayerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Shared parameterized decision engine for rule-based and custom-tuned heuristic bots.
 */
public final class HeuristicEngine {
    private HeuristicEngine() {
    }

    public static PlayerAction decide(String botId, HeuristicConfig cfg, PlayerView view, Random random) {
        LegalActions legal = view.legalActions();
        if (view.myHoleCards().size() < 2) {
            return safePassive(botId, legal);
        }

        double roll = random.nextDouble();
        double bb = Math.max(1.0, view.config().bigBlind());
        double callPressure = legal.canCall()
                ? (double) legal.callAmount() / Math.max(1.0, view.totalPot() + legal.callAmount())
                : 0.0;

        if (view.phase() == GamePhase.PRE_FLOP) {
            return decidePreflop(botId, cfg, view, legal, roll, callPressure, bb);
        }
        return decidePostflop(botId, cfg, view, legal, roll, callPressure);
    }

    private static PlayerAction decidePreflop(
            String botId,
            HeuristicConfig cfg,
            PlayerView view,
            LegalActions legal,
            double roll,
            double callPressure,
            double bb
    ) {
        double strength = PokerMath.evaluatePreflopStrength(view.myHoleCards().get(0), view.myHoleCards().get(1));
        boolean facingRaise = view.currentBet() > bb;
        double pressureOffset = facingRaise ? callPressure * 0.25 : 0.0;
        double callThreshold = cfg.preflopCallBase() + pressureOffset;
        double raiseThreshold = cfg.raiseScalesWithCallPressure()
                ? Math.min(0.92, cfg.preflopRaiseBase() + pressureOffset)
                : cfg.preflopRaiseBase();

        if (strength >= raiseThreshold + cfg.preflopStrongRaiseDelta()) {
            if (legal.canRaise()) {
                long target = PokerMath.clamp(
                        Math.round(view.currentBet() * cfg.preflopStrongRaiseMultiplier()),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(botId, target);
            }
            if (legal.canAllIn() && strength >= cfg.preflopAllInStrength()) {
                return PlayerAction.allIn(botId);
            }
        }

        if (strength >= raiseThreshold) {
            if (legal.canRaise() && roll < cfg.preflopOpenRaiseFreq()) {
                long target = PokerMath.clamp(
                        Math.round(Math.max(
                                view.currentBet() * cfg.preflopOpenRaiseMultiplier(),
                                bb * cfg.preflopOpenMinBbMultiplier()
                        )),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(botId, target);
            }
            return legal.canCall() ? PlayerAction.call(botId) : safePassive(botId, legal);
        }

        if (legal.canCheck()) {
            if (roll < cfg.bluffFrequency() * cfg.preflopCheckBluffScale() && legal.canRaise()) {
                long target = PokerMath.clamp(Math.round(bb * 2.5), legal.minRaise(), legal.maxRaise());
                return PlayerAction.raise(botId, target);
            }
            return PlayerAction.check(botId);
        }

        if (strength >= callThreshold) {
            return legal.canCall() ? PlayerAction.call(botId) : safePassive(botId, legal);
        }

        if (!facingRaise && roll < cfg.bluffFrequency() * cfg.preflopDefendBluffScale() && legal.canCall()) {
            return PlayerAction.call(botId);
        }
        return legal.canFold() ? PlayerAction.fold(botId) : safePassive(botId, legal);
    }

    private static PlayerAction decidePostflop(
            String botId,
            HeuristicConfig cfg,
            PlayerView view,
            LegalActions legal,
            double roll,
            double callPressure
    ) {
        List<Card> combined = new ArrayList<>(2 + view.communityCards().size());
        combined.addAll(view.myHoleCards());
        combined.addAll(view.communityCards());

        HandRank rank = HandEvaluator.evaluate(combined);
        double madeStrength = PokerMath.evaluateMadeHandStrength(rank);
        boolean hasDraw = view.communityCards().size() < 5
                && (PokerMath.hasFlushDraw(combined) || PokerMath.hasStraightDraw(combined));
        double totalStrength = Math.min(1.0, madeStrength + (hasDraw ? cfg.postflopDrawBonus() : 0.0));

        if (madeStrength >= 0.84) {
            if (legal.canBet()) {
                long target = PokerMath.clamp(
                        Math.round(Math.max(view.totalPot() * cfg.postflopMonsterBetPotFraction(), legal.minBet())),
                        legal.minBet(),
                        legal.maxBet()
                );
                return PlayerAction.bet(botId, target);
            }
            if (legal.canRaise()) {
                long target = PokerMath.clamp(
                        Math.round(view.currentBet() + view.totalPot() * cfg.postflopMonsterRaisePotFraction()),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(botId, target);
            }
            return legal.canAllIn() ? PlayerAction.allIn(botId) : safePassive(botId, legal);
        }

        if (totalStrength >= cfg.postflopBetThreshold()) {
            if (legal.canBet() && roll < cfg.postflopValueBetFreq()) {
                long target = PokerMath.clamp(
                        Math.round(Math.max(view.totalPot() * 0.55, legal.minBet())),
                        legal.minBet(),
                        legal.maxBet()
                );
                return PlayerAction.bet(botId, target);
            }
            if (legal.canRaise() && madeStrength >= cfg.postflopValueRaiseMinStrength() && roll < cfg.postflopValueRaiseFreq()) {
                long target = PokerMath.clamp(
                        Math.round(view.currentBet() + view.totalPot() * 0.60),
                        legal.minRaise(),
                        legal.maxRaise()
                );
                return PlayerAction.raise(botId, target);
            }
            return legal.canCall() ? PlayerAction.call(botId) : safePassive(botId, legal);
        }

        if (legal.canCheck()) {
            if (legal.canBet() && (hasDraw || roll < cfg.bluffFrequency())) {
                long target = PokerMath.clamp(
                        Math.round(Math.max(view.totalPot() * 0.45, legal.minBet())),
                        legal.minBet(),
                        legal.maxBet()
                );
                return PlayerAction.bet(botId, target);
            }
            return PlayerAction.check(botId);
        }

        double estimatedEquity = Math.min(0.95, totalStrength * cfg.postflopEquityScale());
        if (estimatedEquity + 0.05 >= callPressure) {
            return legal.canCall() ? PlayerAction.call(botId) : safePassive(botId, legal);
        }
        return legal.canFold() ? PlayerAction.fold(botId) : safePassive(botId, legal);
    }

    private static PlayerAction safePassive(String botId, LegalActions legal) {
        if (legal.canCheck()) return PlayerAction.check(botId);
        if (legal.canCall()) return PlayerAction.call(botId);
        if (legal.canFold()) return PlayerAction.fold(botId);
        return PlayerAction.allIn(botId);
    }
}