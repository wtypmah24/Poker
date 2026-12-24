package io.pokerplatform.bots;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.PlayerStatus;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Math-driven, GTO-inspired poker bot (GTO-Math v2).
 *
 * <h2>Architecture &amp; Decision Pipeline</h2>
 * <ol>
 *   <li><b>Initiative Tracking:</b> Tracks {@code wasPreflopAggressor} per hand so the bot can apply
 *       balanced continuation bets (C-Bets) on the flop when it holds the betting lead.</li>
 *   <li><b>Preflop Engine:</b> Routes decisions across four regimes based on effective stack depth
 *       (in big blinds) and facing bet size:
 *       <ul>
 *         <li><i>Short-stack Push/Fold</i> (&le; 13 BB effective)</li>
 *         <li><i>Unopened / Limped Pot</i> (facing &le; 1 BB): positional open-raises + limper isolation</li>
 *         <li><i>Facing Open-Raise</i> (1–4.5 BB): polarized 3-betting + positional calling ranges</li>
 *         <li><i>Facing 3-Bet / 4-Bet</i> (&gt; 4.5 BB): tight value 4-betting/shoving + pot-odds defense</li>
 *       </ul>
 *       Hand thresholds use the normalized Chen-style score in {@code [0.0, 1.0]} from
 *       {@link PokerMath#evaluatePreflopStrength(Card, Card)} (e.g., {@code ~0.30} &approx; suited connectors /
 *       medium pairs, {@code ~0.50} &approx; Broadway / mid-high pairs, {@code 0.70+} &approx; QQ+/AK).</li>
 *   <li><b>Postflop Engine:</b> Estimates equity via {@link PokerMath#estimateRangeFilteredEquity}
 *       ({@value #MC_ROLLOUTS} rollouts), evaluates Stack-to-Pot Ratio (SPR) commitment thresholds,
 *       and compares equity against Pot Odds and Minimum Defense Frequency (MDF).</li>
 * </ol>
 */
public final class GtoMathBot implements PokerBot {

    /**
     * Effective stack threshold (in BB) below which the bot switches to Push/Fold play.
     */
    private static final double SHORT_STACK_BB = 13.0;
    private static final double PUSH_THRESHOLD_LATE = 0.42;
    private static final double PUSH_THRESHOLD_BLIND = 0.48;
    private static final double PUSH_THRESHOLD_EARLY = 0.54;
    private static final double PUSH_VS_RAISE_MIN_STRENGTH = 0.58;
    private static final double PUSH_MAX_POT_ODDS = 0.35;
    private static final double SHORT_STACK_CALL_BASE = 0.50;
    private static final double SHORT_STACK_CALL_ODDS_WEIGHT = 0.35;

    /**
     * Positional open-raise thresholds (tighter early, wider on the Button / Heads-Up).
     */
    private static final double OPEN_THRESHOLD_HU_BTN = 0.28;
    private static final double OPEN_THRESHOLD_HU_BB = 0.46;
    private static final double OPEN_THRESHOLD_BTN = 0.33;
    private static final double OPEN_THRESHOLD_LATE = 0.37;
    private static final double OPEN_THRESHOLD_MID = 0.43;
    private static final double OPEN_THRESHOLD_BLIND = 0.42;
    private static final double OPEN_THRESHOLD_EARLY = 0.48;

    private static final double OPEN_SIZE_BASE_BB = 2.5;
    private static final double OPEN_SIZE_BLIND_ISO_BB = 3.2;
    private static final double SB_LIMP_CALL_MAX_ODDS = 0.22;
    private static final double SB_LIMP_CALL_MIN_STRENGTH = 0.30;

    /**
     * Facing an open-raise (bet <= 4.5 BB) vs facing a 3-bet or larger (> 4.5 BB).
     */
    private static final double FACING_OPEN_MAX_BB = 4.5;
    private static final double VALUE_3BET_STRENGTH = 0.69;
    private static final double BLUFF_3BET_MIN_STRENGTH = 0.48;
    private static final double BLUFF_3BET_MAX_STRENGTH = 0.56;
    private static final double BLUFF_3BET_FREQ = 0.24;
    private static final double THREE_BET_MULT_LATE = 3.0;
    private static final double THREE_BET_MULT_OOP = 3.4;

    private static final double CALL_OPEN_BASE_IP = 0.40;
    private static final double CALL_OPEN_ODDS_WEIGHT_IP = 0.42;
    private static final double CALL_OPEN_BASE_OOP = 0.49;
    private static final double CALL_OPEN_ODDS_WEIGHT_OOP = 0.45;

    private static final double FOUR_BET_VALUE_STRENGTH = 0.82;
    private static final double FOUR_BET_ALLIN_STRENGTH = 0.89;
    private static final double FOUR_BET_FREQ = 0.78;
    private static final double FOUR_BET_RAISE_MULT = 2.4;
    private static final double STACK_COMMIT_RATIO = 0.55;
    private static final double CALL_3BET_BASE = 0.64;
    private static final double CALL_3BET_ODDS_WEIGHT = 0.35;

    /**
     * Postflop equity, SPR, and pot-fraction sizing constants.
     */
    private static final int MC_ROLLOUTS = 240;
    private static final double SERIOUS_POT_BB = 8.0;
    private static final double MONSTER_EQUITY = 0.76;
    private static final double MONSTER_TRIPS_EQUITY = 0.62;
    private static final double MONSTER_HU_TWOPAIR_EQUITY = 0.64;
    private static final double MONSTER_BET_FREQ = 0.88;
    private static final double MONSTER_BET_POT_FRAC_FLOP_TURN = 0.66;
    private static final double MONSTER_BET_POT_FRAC_RIVER = 0.78;
    private static final double MONSTER_SHOVE_SPR = 1.25;

    private static final double VALUE_EQUITY_HU = 0.54;
    private static final double VALUE_EQUITY_MULTIWAY = 0.60;
    private static final double VALUE_MULTIWAY_ONEPAIR_EQUITY = 0.64;
    private static final double VALUE_BET_FREQ = 0.68;
    private static final double VALUE_BET_POT_FRAC = 0.48;

    private static final double CBET_FREQ_WITH_DRAW = 0.72;
    private static final double CBET_FREQ_DECENT_EQUITY = 0.55;
    private static final double CBET_EQUITY_CUTOFF = 0.34;
    private static final double CBET_FREQ_AIR = 0.35;
    private static final double CBET_POT_FRAC = 0.38;

    private static final double DRAW_SEMIBLUFF_MIN_EQUITY = 0.30;
    private static final double DRAW_SEMIBLUFF_FREQ = 0.55;
    private static final double DRAW_SEMIBLUFF_POT_FRAC = 0.55;

    private static final double RIVER_BLUFF_MAX_EQUITY = 0.24;
    private static final double RIVER_BLUFF_FREQ = 0.14;
    private static final double RIVER_BLUFF_POT_FRAC = 0.70;

    private static final double VALUE_RAISE_EQUITY = 0.80;
    private static final double VALUE_RAISE_TRIPS_EQUITY = 0.70;
    private static final double VALUE_RAISE_FREQ = 0.75;
    private static final double VALUE_RAISE_POT_FRAC = 0.85;
    private static final double RAISE_SHOVE_SPR = 1.6;
    private static final double CALL_SHOVE_SPR = 1.2;

    private static final double DRAW_RAISE_MIN_EQUITY = 0.42;
    private static final double DRAW_RAISE_FREQ = 0.26;
    private static final double DRAW_RAISE_POT_FRAC = 0.75;

    /**
     * Equity buffers added on top of raw pot odds to account for reverse implied odds / realization.
     */
    private static final double CALL_MARGIN_RIVER = 0.05;
    private static final double CALL_MARGIN_DRAW = -0.04;
    private static final double CALL_MARGIN_DEFAULT = 0.02;
    private static final double CALL_MARGIN_MULTIWAY_ONEPAIR = 0.05;

    private static final double SMALL_BET_POT_FRAC = 0.25;
    private static final double SMALL_BET_ODDS_DISCOUNT = 0.90;
    private static final double OVERBET_POT_FRAC = 1.1;
    private static final double MDF_DEFENSE_WEIGHT = 0.85;
    private static final double MAX_OVERBET_CALL_EQUITY = 0.64;

    private final String id;
    private final String name;
    private final Random random;

    private long currentHandNumber = -1;
    private boolean wasPreflopAggressor = false;

    public GtoMathBot(String id, String name, long seed) {
        this.id = id;
        this.name = name;
        this.random = new Random(seed);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String style() {
        return BotType.GTO_MATH.name();
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        if (view.handNumber() != currentHandNumber) {
            currentHandNumber = view.handNumber();
            wasPreflopAggressor = false;
        }

        LegalActions legal = view.legalActions();
        if (view.myHoleCards().size() < 2) {
            return safePassive(legal);
        }

        if (view.phase() == GamePhase.PRE_FLOP) {
            return decidePreflop(view, legal);
        }
        return decidePostflop(view, legal);
    }

    private PlayerAction decidePreflop(PlayerView view, LegalActions legal) {
        Card c1 = view.myHoleCards().get(0);
        Card c2 = view.myHoleCards().get(1);
        double strength = PokerMath.evaluatePreflopStrength(c1, c2);
        double roll = random.nextDouble();

        double bb = Math.max(1.0, view.config().bigBlind());
        SeatView me = PokerMath.findSeat(view, id);
        long myStack = me != null ? me.stack() : 0L;
        long myStreetContrib = me != null ? me.streetContribution() : 0L;
        double effStackBb = (myStack + myStreetContrib) / bb;

        int activeCount = PokerMath.countPlayersInHand(view);
        int maxSeats = Math.max(2, view.config().maxSeats());
        int mySeatIdx = me != null ? me.seatIndex() : 0;
        int distFromBtn = Math.floorMod(mySeatIdx - Math.max(0, view.buttonSeat()), maxSeats);

        boolean isHeadsUp = activeCount <= 2;
        boolean isButton = me != null && me.isDealer();
        boolean isLatePos = isButton || distFromBtn == maxSeats - 1 || (isHeadsUp && me != null && me.isSmallBlind());
        boolean isMidPos = !isLatePos && distFromBtn >= Math.max(2, maxSeats / 2);
        boolean isBlind = me != null && (me.isSmallBlind() || me.isBigBlind());

        double potOdds = legal.canCall()
                ? (double) legal.callAmount() / Math.max(1.0, view.totalPot() + legal.callAmount())
                : 0.0;

        if (effStackBb <= SHORT_STACK_BB) {
            return decideShortStackPreflop(view, legal, strength, potOdds, bb, isLatePos, isBlind);
        }
        if (view.currentBet() <= bb) {
            return decideOpenOrIsoPreflop(
                    view, legal, strength, potOdds, bb, isHeadsUp, isButton, isLatePos, isMidPos, isBlind
            );
        }
        if (view.currentBet() <= bb * FACING_OPEN_MAX_BB) {
            return decideFacingOpenRaise(view, legal, c1, c2, strength, potOdds, roll, me, isLatePos);
        }
        return decideFacing3BetOrMore(view, legal, strength, potOdds, roll, myStack);
    }

    private PlayerAction decideShortStackPreflop(
            PlayerView view, LegalActions legal, double strength, double potOdds,
            double bb, boolean isLatePos, boolean isBlind
    ) {
        double pushThreshold = isLatePos ? PUSH_THRESHOLD_LATE
                : (isBlind ? PUSH_THRESHOLD_BLIND : PUSH_THRESHOLD_EARLY);
        if (strength >= pushThreshold && legal.canAllIn()) {
            if (view.currentBet() <= bb || strength >= PUSH_VS_RAISE_MIN_STRENGTH || potOdds <= PUSH_MAX_POT_ODDS) {
                wasPreflopAggressor = true;
                return PlayerAction.allIn(id);
            }
        }
        if (legal.canCheck()) return PlayerAction.check(id);
        if (legal.canCall() && strength >= SHORT_STACK_CALL_BASE + potOdds * SHORT_STACK_CALL_ODDS_WEIGHT) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decideOpenOrIsoPreflop(
            PlayerView view, LegalActions legal, double strength, double potOdds, double bb,
            boolean isHeadsUp, boolean isButton, boolean isLatePos, boolean isMidPos, boolean isBlind
    ) {
        int limpers = countPreflopLimpers(view, bb);
        double openThreshold = isHeadsUp
                ? (isButton ? OPEN_THRESHOLD_HU_BTN : OPEN_THRESHOLD_HU_BB)
                : (isButton ? OPEN_THRESHOLD_BTN
                : (isLatePos ? OPEN_THRESHOLD_LATE
                : (isMidPos ? OPEN_THRESHOLD_MID
                : (isBlind ? OPEN_THRESHOLD_BLIND : OPEN_THRESHOLD_EARLY))));

        if (strength >= openThreshold) {
            // Add +1 BB per limper to isolate weak limping ranges heads-up
            double sizeBb = (isBlind && !isHeadsUp ? OPEN_SIZE_BLIND_ISO_BB : OPEN_SIZE_BASE_BB) + limpers;
            long openSize = Math.round(bb * sizeBb);
            if (legal.canRaise()) {
                wasPreflopAggressor = true;
                return PlayerAction.raise(id, PokerMath.clamp(openSize, legal.minRaise(), legal.maxRaise()));
            }
            if (legal.canBet()) {
                wasPreflopAggressor = true;
                return PlayerAction.bet(id, PokerMath.clamp(openSize, legal.minBet(), legal.maxBet()));
            }
        }

        if (legal.canCheck()) return PlayerAction.check(id);
        if (legal.canCall() && potOdds <= SB_LIMP_CALL_MAX_ODDS && strength >= SB_LIMP_CALL_MIN_STRENGTH) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decideFacingOpenRaise(
            PlayerView view, LegalActions legal, Card c1, Card c2, double strength,
            double potOdds, double roll, SeatView me, boolean isLatePos
    ) {
        boolean value3Bet = strength >= VALUE_3BET_STRENGTH;
        boolean bluff3Bet = !value3Bet
                && strength >= BLUFF_3BET_MIN_STRENGTH
                && strength <= BLUFF_3BET_MAX_STRENGTH
                && (c1.suit() == c2.suit())
                && roll < BLUFF_3BET_FREQ;

        if ((value3Bet || bluff3Bet) && legal.canRaise()) {
            wasPreflopAggressor = true;
            long target = Math.round(view.currentBet() * (isLatePos ? THREE_BET_MULT_LATE : THREE_BET_MULT_OOP));
            return PlayerAction.raise(id, PokerMath.clamp(target, legal.minRaise(), legal.maxRaise()));
        }

        double callThreshold = (isLatePos || (me != null && me.isBigBlind()))
                ? CALL_OPEN_BASE_IP + potOdds * CALL_OPEN_ODDS_WEIGHT_IP
                : CALL_OPEN_BASE_OOP + potOdds * CALL_OPEN_ODDS_WEIGHT_OOP;

        if (legal.canCall() && strength >= callThreshold) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decideFacing3BetOrMore(
            PlayerView view, LegalActions legal, double strength, double potOdds, double roll, long myStack
    ) {
        if (strength >= FOUR_BET_VALUE_STRENGTH) {
            if (legal.canRaise() && roll < FOUR_BET_FREQ) {
                wasPreflopAggressor = true;
                long target = Math.round(view.currentBet() * FOUR_BET_RAISE_MULT);
                if (target >= myStack * STACK_COMMIT_RATIO && legal.canAllIn()) {
                    return PlayerAction.allIn(id);
                }
                return PlayerAction.raise(id, PokerMath.clamp(target, legal.minRaise(), legal.maxRaise()));
            }
            if (legal.canAllIn() && strength >= FOUR_BET_ALLIN_STRENGTH) {
                wasPreflopAggressor = true;
                return PlayerAction.allIn(id);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        double call3BetThreshold = CALL_3BET_BASE + potOdds * CALL_3BET_ODDS_WEIGHT;
        if (legal.canCall() && strength >= call3BetThreshold) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decidePostflop(PlayerView view, LegalActions legal) {
        List<Card> hole = view.myHoleCards();
        List<Card> board = view.communityCards();
        List<Card> combined = new ArrayList<>(hole.size() + board.size());
        combined.addAll(hole);
        combined.addAll(board);

        HandRank madeRank = HandEvaluator.evaluate(combined);
        HandCategory cat = madeRank.category();
        boolean onFlop = board.size() == 3;
        boolean onRiver = board.size() == 5;
        boolean hasDraw = !onRiver && (PokerMath.hasFlushDraw(combined) || PokerMath.hasStraightDraw(combined));

        int oppCount = Math.max(1, PokerMath.countPlayersInHand(view) - 1);
        double bb = Math.max(1.0, view.config().bigBlind());
        boolean multiway = oppCount >= 2;
        boolean facingBet = legal.canCall();
        boolean seriousPot = view.totalPot() >= bb * SERIOUS_POT_BB || facingBet;

        double equity = PokerMath.estimateRangeFilteredEquity(
                hole, board, oppCount, MC_ROLLOUTS, seriousPot, facingBet, random
        );

        SeatView me = PokerMath.findSeat(view, id);
        long myStack = me != null ? me.stack() : 0L;
        long pot = Math.max(view.config().bigBlind(), view.totalPot());
        double spr = (double) myStack / pot;
        double roll = random.nextDouble();

        if (legal.canCheck()) {
            return decidePostflopCheck(legal, cat, equity, spr, pot, oppCount, multiway, onFlop, onRiver, hasDraw, roll);
        }
        return decidePostflopFacingBet(view, legal, cat, equity, spr, pot, multiway, onRiver, hasDraw, roll);
    }

    private PlayerAction decidePostflopCheck(
            LegalActions legal, HandCategory cat, double equity, double spr, long pot,
            int oppCount, boolean multiway, boolean onFlop, boolean onRiver, boolean hasDraw, double roll
    ) {
        boolean monster = equity >= MONSTER_EQUITY
                || (cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() && equity >= MONSTER_TRIPS_EQUITY)
                || (!multiway && cat.ordinal() >= HandCategory.TWO_PAIR.ordinal() && equity >= MONSTER_HU_TWOPAIR_EQUITY);

        if (monster) {
            if (roll < MONSTER_BET_FREQ && legal.canBet()) {
                double frac = onRiver ? MONSTER_BET_POT_FRAC_RIVER : MONSTER_BET_POT_FRAC_FLOP_TURN;
                long target = Math.round(Math.max(pot * frac, legal.minBet()));
                if (spr <= MONSTER_SHOVE_SPR && legal.canAllIn()) {
                    return PlayerAction.allIn(id);
                }
                return PlayerAction.bet(id, PokerMath.clamp(target, legal.minBet(), legal.maxBet()));
            }
            return PlayerAction.check(id);
        }

        double valueThreshold = multiway ? VALUE_EQUITY_MULTIWAY : VALUE_EQUITY_HU;
        boolean strongEnoughForMultiway = !multiway
                || cat.ordinal() >= HandCategory.TWO_PAIR.ordinal()
                || equity >= VALUE_MULTIWAY_ONEPAIR_EQUITY;
        if (equity >= valueThreshold && strongEnoughForMultiway) {
            if (roll < VALUE_BET_FREQ && legal.canBet()) {
                long target = Math.round(Math.max(pot * VALUE_BET_POT_FRAC, legal.minBet()));
                return PlayerAction.bet(id, PokerMath.clamp(target, legal.minBet(), legal.maxBet()));
            }
            return PlayerAction.check(id);
        }

        // Flop continuation bet when holding preflop initiative (HU or 3-way)
        if (onFlop && wasPreflopAggressor && oppCount <= 2 && legal.canBet()) {
            double cbetFreq = hasDraw ? CBET_FREQ_WITH_DRAW
                    : (equity >= CBET_EQUITY_CUTOFF ? CBET_FREQ_DECENT_EQUITY : CBET_FREQ_AIR);
            if (roll < cbetFreq) {
                long target = Math.round(Math.max(pot * CBET_POT_FRAC, legal.minBet()));
                return PlayerAction.bet(id, PokerMath.clamp(target, legal.minBet(), legal.maxBet()));
            }
        }

        // Semi-bluff strong draws on flop/turn to build fold equity + pot
        if (!onRiver && hasDraw && equity >= DRAW_SEMIBLUFF_MIN_EQUITY && roll < DRAW_SEMIBLUFF_FREQ && legal.canBet()) {
            long target = Math.round(Math.max(pot * DRAW_SEMIBLUFF_POT_FRAC, legal.minBet()));
            return PlayerAction.bet(id, PokerMath.clamp(target, legal.minBet(), legal.maxBet()));
        }

        // Occasional polarized river bluff in heads-up pots with missed air
        if (onRiver && !multiway && equity < RIVER_BLUFF_MAX_EQUITY && roll < RIVER_BLUFF_FREQ && legal.canBet()) {
            long target = Math.round(Math.max(pot * RIVER_BLUFF_POT_FRAC, legal.minBet()));
            return PlayerAction.bet(id, PokerMath.clamp(target, legal.minBet(), legal.maxBet()));
        }

        return PlayerAction.check(id);
    }

    private PlayerAction decidePostflopFacingBet(
            PlayerView view, LegalActions legal, HandCategory cat, double equity, double spr, long pot,
            boolean multiway, boolean onRiver, boolean hasDraw, double roll
    ) {
        double toCall = legal.callAmount();
        double potOdds = toCall / Math.max(1.0, pot + toCall);
        double mdf = pot / Math.max(1.0, pot + toCall);

        if (equity >= VALUE_RAISE_EQUITY
                || (cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() && equity >= VALUE_RAISE_TRIPS_EQUITY)) {
            if (legal.canRaise() && roll < VALUE_RAISE_FREQ) {
                long desired = Math.round(view.currentBet() + pot * VALUE_RAISE_POT_FRAC);
                if (spr <= RAISE_SHOVE_SPR && legal.canAllIn()) {
                    return PlayerAction.allIn(id);
                }
                return PlayerAction.raise(id, PokerMath.clamp(desired, legal.minRaise(), legal.maxRaise()));
            }
            if (legal.canAllIn() && spr <= CALL_SHOVE_SPR) {
                return PlayerAction.allIn(id);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        if (!onRiver && hasDraw && equity >= DRAW_RAISE_MIN_EQUITY && legal.canRaise() && roll < DRAW_RAISE_FREQ) {
            long desired = Math.round(view.currentBet() + pot * DRAW_RAISE_POT_FRAC);
            return PlayerAction.raise(id, PokerMath.clamp(desired, legal.minRaise(), legal.maxRaise()));
        }

        double margin = onRiver ? CALL_MARGIN_RIVER : (hasDraw ? CALL_MARGIN_DRAW : CALL_MARGIN_DEFAULT);
        if (multiway && cat.ordinal() <= HandCategory.ONE_PAIR.ordinal()) {
            margin += CALL_MARGIN_MULTIWAY_ONEPAIR;
        }
        double requiredEquity = potOdds + margin;

        if (toCall <= pot * SMALL_BET_POT_FRAC) {
            requiredEquity = Math.min(requiredEquity, potOdds * SMALL_BET_ODDS_DISCOUNT);
        }
        if (toCall > pot * OVERBET_POT_FRAC) {
            double lowerBound = Math.min(requiredEquity, MAX_OVERBET_CALL_EQUITY);
            requiredEquity = Math.clamp(1.0 - mdf * MDF_DEFENSE_WEIGHT, lowerBound, MAX_OVERBET_CALL_EQUITY);
        }

        if (legal.canCall() && equity >= requiredEquity) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction safePassive(LegalActions legal) {
        if (legal.canCheck()) return PlayerAction.check(id);
        if (legal.canCall()) return PlayerAction.call(id);
        if (legal.canFold()) return PlayerAction.fold(id);
        return PlayerAction.allIn(id);
    }

    private int countPreflopLimpers(PlayerView view, double bb) {
        int limps = 0;
        for (SeatView s : view.seats()) {
            if (!id.equals(s.playerId())
                    && (s.status() == PlayerStatus.ACTIVE || s.status() == PlayerStatus.ALL_IN)
                    && !s.isBigBlind()
                    && s.streetContribution() >= bb) {
                limps++;
            }
        }
        return limps;
    }
}