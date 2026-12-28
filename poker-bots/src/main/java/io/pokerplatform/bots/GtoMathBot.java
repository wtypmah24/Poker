package io.pokerplatform.bots;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.PlayerStatus;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;
import io.pokerplatform.nn.OpponentTracker;
import io.pokerplatform.nn.OpponentTracker.OpponentSummary;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Adaptive math-driven poker bot combining GTO baselines with live opponent exploitation
 * and explicit Expected Value (EV) optimization across candidate actions and bet sizes (GTO-Math v3).
 *
 * <h2>Decision Pipeline</h2>
 * <ol>
 *   <li><b>Live Opponent Modeling:</b> Tracks table {@code VPIP}, {@code PFR}, street fold rates,
 *       and postflop aggression via {@link OpponentTracker} using public {@link PlayerView} updates
 *       (and optional {@link HandEventObserver} event refinement). Exploitative shifts are weighted by
 *       {@code confidence} in {@code [0, 1]} so early play stays close to GTO baselines.</li>
 *   <li><b>Adaptive Preflop Engine:</b> Routes decisions across Push/Fold (&le; 13 BB), Open/Isolation,
 *       Facing Open-Raise, and Facing 3-Bet+, adjusting steal ranges, 3-bet bluff frequency, and
 *       call-down thresholds based on opponent tendencies.</li>
 *   <li><b>Postflop EV Optimizer:</b> Estimates range-filtered Monte Carlo equity ({@value #MC_ROLLOUTS}
 *       rollouts calibrated by opponent {@code VPIP}), evaluates EV in chips for {@code Fold},
 *       {@code Check}, {@code Call}, candidate {@code Bet} sizes ({@code 33%, 55%, 80%, 120%} pot),
 *       candidate {@code Raise} sizes ({@code 65%, 100%} pot), and {@code All-In}, accounting for
 *       empirical Fold Equity and range contraction upon being called.</li>
 *   <li><b>Mixed-Strategy Softmax Selection:</b> Samples among near-optimal actions within
 *       {@value #EV_MIX_WINDOW_POT_FRAC} of pot from {@code maxEV} to preserve unpredictability.</li>
 * </ol>
 */
public final class GtoMathBot implements PokerBot, HandEventObserver {

    /**
     * Baseline GTO priors blended with observed opponent stats according to confidence.
     */
    private static final double PRIOR_VPIP = 0.24;
    private static final double PRIOR_PFR = 0.18;
    private static final double PRIOR_FLOP_FOLD = 0.40;
    private static final double PRIOR_TR_FOLD = 0.35;
    private static final double PRIOR_FLOP_AGGRO = 0.30;
    private static final double PRIOR_TR_AGGRO = 0.28;

    /**
     * Preflop constants (normalized Chen score in [0, 1] and sizing in BB).
     */
    private static final double SHORT_STACK_BB = 13.0;
    private static final double PUSH_THRESHOLD_LATE = 0.42;
    private static final double PUSH_THRESHOLD_BLIND = 0.48;
    private static final double PUSH_THRESHOLD_EARLY = 0.54;
    private static final double PUSH_VS_RAISE_MIN_STRENGTH = 0.58;
    private static final double PUSH_MAX_POT_ODDS = 0.35;
    private static final double SHORT_STACK_CALL_BASE = 0.50;
    private static final double SHORT_STACK_CALL_ODDS_WEIGHT = 0.35;

    private static final double OPEN_THRESHOLD_HU_BTN = 0.28;
    private static final double OPEN_THRESHOLD_HU_BB = 0.46;
    private static final double OPEN_THRESHOLD_BTN = 0.33;
    private static final double OPEN_THRESHOLD_LATE = 0.37;
    private static final double OPEN_THRESHOLD_MID = 0.43;
    private static final double OPEN_THRESHOLD_BLIND = 0.42;
    private static final double OPEN_THRESHOLD_EARLY = 0.48;

    private static final double OPEN_SIZE_BASE_BB = 2.5;
    private static final double OPEN_SIZE_BLIND_ISO_BB = 3.2;
    private static final double STATION_EXTRA_OPEN_BB = 0.5;
    private static final double SB_LIMP_CALL_MAX_ODDS = 0.22;
    private static final double SB_LIMP_CALL_MIN_STRENGTH = 0.30;

    private static final double FACING_OPEN_MAX_BB = 4.5;
    private static final double VALUE_3BET_STRENGTH = 0.69;
    private static final double BLUFF_3BET_MIN_STRENGTH = 0.48;
    private static final double BLUFF_3BET_MAX_STRENGTH = 0.56;
    private static final double BLUFF_3BET_BASE_FREQ = 0.24;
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
     * Postflop EV engine & candidate sizing constants.
     */
    private static final int MC_ROLLOUTS = 240;
    private static final double SERIOUS_POT_BB = 8.0;
    private static final double[] BET_POT_FRACTIONS = {0.33, 0.55, 0.80, 1.20};
    private static final double[] RAISE_POT_FRACTIONS = {0.65, 1.00};

    private static final double GTO_FE_DAMPING_NO_INITIATIVE = 0.85;
    private static final double GTO_FE_DAMPING_CBET = 0.94;
    private static final double CBET_FE_BONUS = 0.04;
    private static final double MULTIWAY_FE_DECAY = 0.75;
    private static final double WET_BOARD_FE_MULT = 0.88;
    private static final double DRY_BOARD_FE_MULT = 1.05;

    private static final double REALIZATION_IP = 1.02;
    private static final double REALIZATION_OOP = 0.92;
    private static final double WET_BOARD_CHECK_PENALTY = 0.06;
    private static final double DRAW_IMPLIED_ODDS_POT_FRAC = 0.06;
    private static final double DRAW_MIN_IMPLIED_SPR = 2.5;
    private static final double RIVER_BLUFFCATCH_TAX = 0.03;

    private static final double ALLIN_SPR_THRESHOLD = 1.6;
    private static final double ALLIN_MIN_EQUITY = 0.78;
    private static final double RAISE_MIN_EQUITY_FOR_VALUE = 0.70;
    private static final double RAISE_VARIANCE_DISCOUNT = 0.10;

    /**
     * Softmax mixing controls across near-optimal EV candidates.
     */
    private static final double EV_MIX_WINDOW_POT_FRAC = 0.035;
    private static final double EV_SOFTMAX_TEMP_POT_FRAC = 0.03;

    private final String id;
    private final String name;
    private final Random random;
    private final OpponentTracker opponentTracker = new OpponentTracker();

    private long currentHandNumber = -1;
    private boolean wasPreflopAggressor = false;

    private record EvCandidate(PlayerAction action, double ev) {
    }

    public GtoMathBot(String id, String name, long seed) {
        this.id = id;
        this.name = name;
        this.random = new Random(seed);
    }

    public GtoMathBot(String id, String name) {
        this(id, name, System.nanoTime());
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
    public void observeHandEvents(long bigBlind, List<GameEvent> events) {
        opponentTracker.observeHandEvents(bigBlind, events);
    }

    @Override
    public PlayerAction decide(PlayerView view) {
        if (view.handNumber() != currentHandNumber) {
            currentHandNumber = view.handNumber();
            wasPreflopAggressor = false;
        }

        opponentTracker.observeView(view, id);

        LegalActions legal = view.legalActions();
        if (view.myHoleCards().size() < 2) {
            return safePassive(legal);
        }

        OpponentSummary opp = opponentTracker.snapshotFor(view, id);
        if (view.phase() == GamePhase.PRE_FLOP) {
            return decidePreflop(view, legal, opp);
        }
        return decidePostflopEv(view, legal, opp);
    }

    // -------------------------------------------------------------------------
    // Adaptive Preflop Engine
    // -------------------------------------------------------------------------

    private PlayerAction decidePreflop(PlayerView view, LegalActions legal, OpponentSummary opp) {
        Card c1 = view.myHoleCards().get(0);
        Card c2 = view.myHoleCards().get(1);
        double strength = PokerMath.evaluatePreflopStrength(c1, c2);
        double roll = random.nextDouble();

        double conf = opp.confidence();
        double effVpip = blend(PRIOR_VPIP, opp.avgVpip(), conf);
        double effPfr = blend(PRIOR_PFR, opp.avgPfr(), conf);
        double effFlopFold = blend(PRIOR_FLOP_FOLD, opp.avgFlopFold(), conf);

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
                    view, legal, strength, potOdds, bb, isHeadsUp, isButton, isLatePos, isMidPos, isBlind,
                    effVpip, effFlopFold
            );
        }
        if (view.currentBet() <= bb * FACING_OPEN_MAX_BB) {
            return decideFacingOpenRaise(
                    view, legal, c1, c2, strength, potOdds, roll, me, isLatePos, effVpip, effPfr, effFlopFold
            );
        }
        return decideFacing3BetOrMore(view, legal, strength, potOdds, roll, myStack, effPfr);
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
            boolean isHeadsUp, boolean isButton, boolean isLatePos, boolean isMidPos, boolean isBlind,
            double effVpip, double effFlopFold
    ) {
        int limpers = countPreflopLimpers(view, bb);
        double openThreshold = isHeadsUp
                ? (isButton ? OPEN_THRESHOLD_HU_BTN : OPEN_THRESHOLD_HU_BB)
                : (isButton ? OPEN_THRESHOLD_BTN
                : (isLatePos ? OPEN_THRESHOLD_LATE
                : (isMidPos ? OPEN_THRESHOLD_MID
                : (isBlind ? OPEN_THRESHOLD_BLIND : OPEN_THRESHOLD_EARLY))));

        // Exploit tight tables by stealing wider from late positions; tighten slightly early vs stations
        if (effVpip < 0.18 && (isButton || isLatePos)) {
            openThreshold -= 0.04;
        } else if (effVpip > 0.36 && !isLatePos && !isBlind) {
            openThreshold += 0.03;
        }

        if (strength >= openThreshold) {
            double stationSizeBoost = effFlopFold < 0.32 ? STATION_EXTRA_OPEN_BB : 0.0;
            double sizeBb = (isBlind && !isHeadsUp ? OPEN_SIZE_BLIND_ISO_BB : OPEN_SIZE_BASE_BB)
                    + limpers + stationSizeBoost;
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
            double potOdds, double roll, SeatView me, boolean isLatePos,
            double effVpip, double effPfr, double effFlopFold
    ) {
        // Scale bluff 3-betting up against folders and down against calling stations
        double bluff3BetFreq = BLUFF_3BET_BASE_FREQ * Math.max(0.25, Math.min(1.6, effFlopFold / PRIOR_FLOP_FOLD));
        boolean value3Bet = strength >= (effVpip > 0.38 ? VALUE_3BET_STRENGTH - 0.04 : VALUE_3BET_STRENGTH);
        boolean bluff3Bet = !value3Bet
                && effFlopFold >= 0.32
                && strength >= BLUFF_3BET_MIN_STRENGTH
                && strength <= BLUFF_3BET_MAX_STRENGTH
                && (c1.suit() == c2.suit())
                && roll < bluff3BetFreq;

        if ((value3Bet || bluff3Bet) && legal.canRaise()) {
            wasPreflopAggressor = true;
            long target = Math.round(view.currentBet() * (isLatePos ? THREE_BET_MULT_LATE : THREE_BET_MULT_OOP));
            return PlayerAction.raise(id, PokerMath.clamp(target, legal.minRaise(), legal.maxRaise()));
        }

        double nitTax = effPfr < 0.11 ? 0.04 : (effPfr > 0.26 ? -0.03 : 0.0);
        double callThreshold = ((isLatePos || (me != null && me.isBigBlind()))
                ? CALL_OPEN_BASE_IP + potOdds * CALL_OPEN_ODDS_WEIGHT_IP
                : CALL_OPEN_BASE_OOP + potOdds * CALL_OPEN_ODDS_WEIGHT_OOP) + nitTax;

        if (legal.canCall() && strength >= callThreshold) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    private PlayerAction decideFacing3BetOrMore(
            PlayerView view, LegalActions legal, double strength, double potOdds,
            double roll, long myStack, double effPfr
    ) {
        double valueCutoff = effPfr > 0.26 ? FOUR_BET_VALUE_STRENGTH - 0.05 : FOUR_BET_VALUE_STRENGTH;
        if (strength >= valueCutoff) {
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

        double pfrShift = effPfr < 0.11 ? 0.05 : (effPfr > 0.26 ? -0.05 : 0.0);
        double call3BetThreshold = CALL_3BET_BASE + potOdds * CALL_3BET_ODDS_WEIGHT + pfrShift;
        if (legal.canCall() && strength >= call3BetThreshold) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    // -------------------------------------------------------------------------
    // Postflop EV Action & Sizing Optimizer
    // -------------------------------------------------------------------------

    private PlayerAction decidePostflopEv(PlayerView view, LegalActions legal, OpponentSummary opp) {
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
        boolean wetBoard = PokerMath.isBoardConnected(board) || PokerMath.maxSuitCount(board) >= 3;

        int oppCount = Math.max(1, PokerMath.countPlayersInHand(view) - 1);
        boolean multiway = oppCount >= 2;
        double bb = Math.max(1.0, view.config().bigBlind());
        boolean facingBet = legal.canCall();
        boolean seriousPot = view.totalPot() >= bb * SERIOUS_POT_BB || facingBet;

        double conf = opp.confidence();
        double effVpip = blend(PRIOR_VPIP, opp.avgVpip(), conf);
        double effStreetFold = onFlop
                ? blend(PRIOR_FLOP_FOLD, opp.avgFlopFold(), conf)
                : blend(PRIOR_TR_FOLD, opp.avgTrFold(), conf);
        double effStreetAggro = onFlop
                ? blend(PRIOR_FLOP_AGGRO, opp.avgFlopAggro(), conf)
                : blend(PRIOR_TR_AGGRO, opp.avgTrAggro(), conf);

        double rawEquity = PokerMath.estimateRangeFilteredEquity(
                hole, board, oppCount, MC_ROLLOUTS, seriousPot, facingBet, effVpip, random
        );

        SeatView me = PokerMath.findSeat(view, id);
        long myStack = me != null ? me.stack() : 0L;
        long myStreetContrib = me != null ? me.streetContribution() : 0L;
        long pot = Math.max(view.config().bigBlind(), view.totalPot());
        double spr = (double) myStack / pot;
        boolean isInPosition = isInLatePosition(view, me);

        List<EvCandidate> candidates = new ArrayList<>();

        // 1. Fold (baseline 0 EV when facing a bet)
        if (legal.canFold() && !legal.canCheck()) {
            candidates.add(new EvCandidate(PlayerAction.fold(id), 0.0));
        }

        // 2. Check (realized equity * pot, penalized on wet boards with vulnerable value)
        if (legal.canCheck()) {
            double realization = onRiver ? 1.0 : (isInPosition ? REALIZATION_IP : REALIZATION_OOP);
            if (!onRiver && wetBoard && rawEquity >= 0.45 && rawEquity < 0.85) {
                realization -= WET_BOARD_CHECK_PENALTY;
            }
            if (multiway && cat.ordinal() <= HandCategory.ONE_PAIR.ordinal()) {
                realization -= 0.04;
            }
            candidates.add(new EvCandidate(PlayerAction.check(id), rawEquity * realization * pot));
        }

        // 3. Call (adjusted for villain aggression, multiway pairs, and implied odds)
        if (legal.canCall()) {
            double toCall = legal.callAmount();
            double equityVsBet = adjustEquityVsBet(
                    rawEquity, cat, multiway, onRiver, effStreetAggro
            );
            double callEv = equityVsBet * (pot + toCall) - (1.0 - equityVsBet) * toCall;
            if (!onRiver && hasDraw && spr >= DRAW_MIN_IMPLIED_SPR) {
                callEv += DRAW_IMPLIED_ODDS_POT_FRAC * pot;
            }
            if (onRiver && cat.ordinal() <= HandCategory.ONE_PAIR.ordinal()) {
                callEv -= RIVER_BLUFFCATCH_TAX * toCall;
            }
            candidates.add(new EvCandidate(PlayerAction.call(id), callEv));
        }

        // 4. Candidate Bet sizes
        if (legal.canBet()) {
            addBetCandidates(
                    candidates, legal, pot, myStack, spr, rawEquity, hasDraw,
                    onFlop, onRiver, wetBoard, oppCount, effStreetFold
            );
        }

        // 5. Candidate Raise sizes (and All-In)
        if (legal.canRaise()) {
            addRaiseCandidates(
                    candidates, view, legal, pot, myStack, myStreetContrib, spr,
                    rawEquity, hasDraw, onFlop, onRiver, wetBoard, oppCount, effStreetFold
            );
        } else if (legal.canAllIn() && shouldConsiderAllIn(spr, rawEquity, hasDraw, onRiver)) {
            long allInAdded = myStack;
            if (allInAdded > 0) {
                double ratio = (double) allInAdded / pot;
                double fe = estimateFoldEquity(ratio, onFlop, wetBoard, oppCount, effStreetFold, true);
                double eqCalled = estimateEquityWhenCalled(rawEquity, fe, hasDraw, onRiver);
                double raiseDelta = Math.max(0.0, allInAdded - (legal.canCall() ? legal.callAmount() : 0L));
                double ev = fe * pot + (1.0 - fe) * (eqCalled * (pot + allInAdded + raiseDelta) - allInAdded);
                candidates.add(new EvCandidate(PlayerAction.allIn(id), ev));
            }
        }

        if (candidates.isEmpty()) {
            return safePassive(legal);
        }
        return pickSoftmaxEvAction(candidates, pot);
    }

    private void addBetCandidates(
            List<EvCandidate> candidates,
            LegalActions legal,
            long pot,
            long myStack,
            double spr,
            double rawEquity,
            boolean hasDraw,
            boolean onFlop,
            boolean onRiver,
            boolean wetBoard,
            int oppCount,
            double effStreetFold
    ) {
        Set<Long> seenTargets = new HashSet<>();
        for (double frac : BET_POT_FRACTIONS) {
            long target = PokerMath.clamp(Math.round(Math.max(pot * frac, legal.minBet())), legal.minBet(), legal.maxBet());
            if (!seenTargets.add(target)) continue;

            double ratio = (double) target / pot;
            double fe = estimateFoldEquity(ratio, onFlop, wetBoard, oppCount, effStreetFold, false);
            double eqCalled = estimateEquityWhenCalled(rawEquity, fe, hasDraw, onRiver);
            double ev = fe * pot + (1.0 - fe) * (eqCalled * (pot + 2.0 * target) - target);
            candidates.add(new EvCandidate(PlayerAction.bet(id, target), ev));
        }

        if (legal.canAllIn() && shouldConsiderAllIn(spr, rawEquity, hasDraw, onRiver) && seenTargets.add(myStack)) {
            double ratio = (double) myStack / pot;
            double fe = estimateFoldEquity(ratio, onFlop, wetBoard, oppCount, effStreetFold, false);
            double eqCalled = estimateEquityWhenCalled(rawEquity, fe, hasDraw, onRiver);
            double ev = fe * pot + (1.0 - fe) * (eqCalled * (pot + 2.0 * myStack) - myStack);
            candidates.add(new EvCandidate(PlayerAction.allIn(id), ev));
        }
    }

    private void addRaiseCandidates(
            List<EvCandidate> candidates,
            PlayerView view,
            LegalActions legal,
            long pot,
            long myStack,
            long myStreetContrib,
            double spr,
            double rawEquity,
            boolean hasDraw,
            boolean onFlop,
            boolean onRiver,
            boolean wetBoard,
            int oppCount,
            double effStreetFold
    ) {
        Set<Long> seenTargets = new HashSet<>();
        for (double frac : RAISE_POT_FRACTIONS) {
            long target = PokerMath.clamp(
                    Math.round(view.currentBet() + pot * frac),
                    legal.minRaise(),
                    legal.maxRaise()
            );
            if (!seenTargets.add(target)) continue;

            long added = Math.max(1L, target - myStreetContrib);
            long raiseDelta = Math.max(0L, target - view.currentBet());
            double ratio = (double) raiseDelta / Math.max(1.0, pot);
            double fe = estimateFoldEquity(ratio, onFlop, wetBoard, oppCount, effStreetFold, true);
            double eqCalled = estimateEquityWhenCalled(rawEquity, fe, hasDraw, onRiver);

            double ev = fe * pot + (1.0 - fe) * (eqCalled * (pot + added + raiseDelta) - added);
            if (rawEquity < RAISE_MIN_EQUITY_FOR_VALUE && !(hasDraw && !onRiver && rawEquity >= 0.40)) {
                ev -= RAISE_VARIANCE_DISCOUNT * pot;
            }
            candidates.add(new EvCandidate(PlayerAction.raise(id, target), ev));
        }

        if (legal.canAllIn() && shouldConsiderAllIn(spr, rawEquity, hasDraw, onRiver)) {
            long added = myStack;
            long raiseDelta = Math.max(0L, added - (legal.canCall() ? legal.callAmount() : 0L));
            double ratio = (double) raiseDelta / Math.max(1.0, pot);
            double fe = estimateFoldEquity(ratio, onFlop, wetBoard, oppCount, effStreetFold, true);
            double eqCalled = estimateEquityWhenCalled(rawEquity, fe, hasDraw, onRiver);
            double ev = fe * pot + (1.0 - fe) * (eqCalled * (pot + added + raiseDelta) - added);
            candidates.add(new EvCandidate(PlayerAction.allIn(id), ev));
        }
    }

    private double adjustEquityVsBet(
            double rawEquity,
            HandCategory cat,
            boolean multiway,
            boolean onRiver,
            double effStreetAggro
    ) {
        double adj = rawEquity;
        if (effStreetAggro < 0.22) {
            adj -= (0.22 - effStreetAggro) * 0.35;
        } else if (effStreetAggro > 0.35) {
            adj += (effStreetAggro - 0.35) * 0.25;
        }
        if (multiway && cat.ordinal() <= HandCategory.ONE_PAIR.ordinal()) {
            adj -= 0.04;
        }
        if (onRiver && cat == HandCategory.HIGH_CARD) {
            adj -= 0.04;
        }
        return Math.max(0.02, Math.min(0.99, adj));
    }

    private double estimateFoldEquity(
            double betToPotRatio,
            boolean onFlop,
            boolean wetBoard,
            int oppCount,
            double effStreetFold,
            boolean isRaise
    ) {
        double initiativeMult = (onFlop && wasPreflopAggressor) ? GTO_FE_DAMPING_CBET : GTO_FE_DAMPING_NO_INITIATIVE;
        double gtoFe = initiativeMult * (betToPotRatio / (1.0 + betToPotRatio));
        double obsFeAtSize = effStreetFold * (0.72 + 0.45 * Math.min(1.5, betToPotRatio));
        double baseFe = 0.45 * gtoFe + 0.55 * obsFeAtSize;

        if (onFlop && wasPreflopAggressor && !isRaise) {
            baseFe += CBET_FE_BONUS;
        }
        if (isRaise) {
            baseFe *= 0.90;
        }
        double textureMult = wetBoard ? WET_BOARD_FE_MULT : DRY_BOARD_FE_MULT;
        double multiwayMult = oppCount <= 1 ? 1.0 : Math.pow(MULTIWAY_FE_DECAY, oppCount - 1);
        return Math.max(0.03, Math.min(0.82, baseFe * textureMult * multiwayMult));
    }

    private static double estimateEquityWhenCalled(double rawEquity, double fe, boolean hasDraw, boolean onRiver) {
        if (onRiver && rawEquity < 0.25) {
            // Pure river air rarely wins once called
            return Math.max(0.01, rawEquity * 0.10);
        }
        double contraction = Math.max(0.12, Math.min(0.72, 0.85 - rawEquity * 0.80));
        double eqCalled = rawEquity * (1.0 - contraction * fe);
        double floor = (!onRiver && hasDraw) ? Math.min(rawEquity, 0.24) : 0.02;
        return Math.max(floor, Math.min(0.98, eqCalled));
    }

    private static boolean shouldConsiderAllIn(double spr, double rawEquity, boolean hasDraw, boolean onRiver) {
        return spr <= ALLIN_SPR_THRESHOLD
                || rawEquity >= ALLIN_MIN_EQUITY
                || (!onRiver && hasDraw && spr <= 2.4 && rawEquity >= 0.45);
    }

    private PlayerAction pickSoftmaxEvAction(List<EvCandidate> candidates, long pot) {
        double maxEv = Double.NEGATIVE_INFINITY;
        for (EvCandidate c : candidates) {
            if (c.ev() > maxEv) {
                maxEv = c.ev();
            }
        }

        double window = pot * EV_MIX_WINDOW_POT_FRAC;
        List<EvCandidate> nearBest = new ArrayList<>();
        for (EvCandidate c : candidates) {
            if (c.ev() >= maxEv - window) {
                nearBest.add(c);
            }
        }

        if (nearBest.size() == 1) {
            return nearBest.get(0).action();
        }

        double temp = Math.max(1.0, pot * EV_SOFTMAX_TEMP_POT_FRAC);
        double[] weights = new double[nearBest.size()];
        double sum = 0.0;
        for (int i = 0; i < nearBest.size(); i++) {
            double w = Math.exp((nearBest.get(i).ev() - maxEv) / temp);
            weights[i] = w;
            sum += w;
        }

        double r = random.nextDouble() * sum;
        double acc = 0.0;
        for (int i = 0; i < nearBest.size(); i++) {
            acc += weights[i];
            if (r <= acc) {
                return nearBest.get(i).action();
            }
        }
        return nearBest.get(nearBest.size() - 1).action();
    }

    private static double blend(double prior, double observed, double confidence) {
        return (1.0 - confidence) * prior + confidence * observed;
    }

    private static boolean isInLatePosition(PlayerView view, SeatView me) {
        if (me == null) return false;
        if (me.isDealer()) return true;
        int maxSeats = Math.max(2, view.config().maxSeats());
        int dist = Math.floorMod(me.seatIndex() - Math.max(0, view.buttonSeat()), maxSeats);
        return dist >= maxSeats - 2;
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