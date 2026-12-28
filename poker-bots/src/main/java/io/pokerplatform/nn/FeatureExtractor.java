package io.pokerplatform.nn;

import io.pokerplatform.bots.PokerMath;
import java.util.stream.Collectors;
import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.eval.HandCategory;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.PlayerStatus;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Named feature extractor and discrete action mapper for Actor-Critic poker models.
 *
 * <h2>Feature Schema &amp; Backward Compatibility</h2>
 * <ul>
 *   <li>Every model checkpoint persists its own {@code featureNames} list. At inference or offline
 *       training time, {@link #buildIndexMap(List)} and {@link #project(float[], int[])} project
 *       the full {@link #FEATURE_DIM}-dimensional state vector onto the model's expected layout.</li>
 *   <li>Features are organized into semantic {@link #FEATURE_GROUPS} so experiments can enable or disable
 *       feature subsets (e.g., excluding Monte Carlo equity or opponent HUD reads).</li>
 * </ul>
 *
 * <h2>Discrete Action Space ({@value #ACTION_COUNT} buckets)</h2>
 * <p>{@code 0 = Fold}, {@code 1 = Check/Call}, {@code 2 = Small Bet/Raise (38% pot)},
 * {@code 3 = Medium Bet/Raise (75% pot)}, {@code 4 = Large Bet/Raise (125% pot)}, {@code 5 = All-In}.</p>
 */
public final class FeatureExtractor {

    /**
     * Discrete action space size:
     * 0 = Fold, 1 = Check/Call, 2 = Bet/Raise S, 3 = Bet/Raise M, 4 = Bet/Raise L, 5 = All-In.
     */
    public static final int ACTION_COUNT = 6;

    private static final int BUCKET_FOLD = 0;
    private static final int BUCKET_PASSIVE = 1;
    private static final int BUCKET_RAISE_SMALL = 2;
    private static final int BUCKET_RAISE_MEDIUM = 3;
    private static final int BUCKET_RAISE_LARGE = 4;
    private static final int BUCKET_ALL_IN = 5;

    /**
     * Pot-fraction sizings for aggressive action buckets and thresholds for reverse mapping.
     */
    private static final double SIZING_SMALL_POT_FRAC = 0.38;
    private static final double SIZING_MEDIUM_POT_FRAC = 0.75;
    private static final double SIZING_LARGE_POT_FRAC = 1.25;
    private static final double BUCKET_SMALL_MAX_RATIO = 0.55;
    private static final double BUCKET_MEDIUM_MAX_RATIO = 0.95;

    /**
     * Deep-stack All-In masking guards (prevents unprovoked 100 BB open-shoves unless enabled).
     */
    private static final long ALL_IN_SHORT_SPR_MULT = 3L;
    private static final double ALL_IN_BIG_CALL_STACK_RATIO = 0.35;

    /**
     * Feature normalization constants.
     */
    private static final float RANK_OFFSET = 2f;
    private static final float RANK_SPAN = 12f;           // Ace (14) - Deuce (2)
    private static final float FALLBACK_PREFLOP_STR = 0.25f;
    private static final int CONNECTED_MAX_GAP = 2;
    private static final int GOOD_KICKER_MIN_RANK = 10;   // Ten or higher
    private static final float HAND_CATEGORY_MAX_ORDINAL = 9f;
    private static final float MAX_BOARD_CARDS = 5f;
    private static final int FLUSH_DANGER_SUIT_COUNT = 3;

    private static final double MAX_STACK_POT_BB_NORM = 200.0;
    private static final double MAX_BET_BB_NORM = 100.0;
    private static final double MAX_SPR_NORM = 20.0;
    private static final double SHORT_STACK_PUSH_FOLD_BB = 15.0;

    private static final double PREFLOP_TIER_UNOPENED_BB = 1.0;
    private static final double PREFLOP_TIER_OPEN_BB = 3.5;
    private static final double PREFLOP_TIER_3BET_BB = 8.0;

    private enum FeatureGroup {
        PHASE("phase"),
        HOLE("hole"),
        HAND("hand"),
        DRAWS("draws"),
        BOARD("board"),
        MC("mc"),
        POT_STACK("pot_stack"),
        TABLE_POS("table_pos"),
        OPP_HUD("opp_hud");

        final String id;

        FeatureGroup(String id) {
            this.id = id;
        }
    }

    /**
     * Canonical ordered feature definitions. Enum ordinal defines the exact index in {@link #CURRENT_FEATURES}.
     */
    private enum Feature {
        // 1. Street (4)
        PHASE_PREFLOP("phase.preflop", FeatureGroup.PHASE),
        PHASE_FLOP("phase.flop", FeatureGroup.PHASE),
        PHASE_TURN("phase.turn", FeatureGroup.PHASE),
        PHASE_RIVER("phase.river", FeatureGroup.PHASE),

        // 2. Hole cards (7)
        HOLE_HI_RANK("hole.hi_rank", FeatureGroup.HOLE),
        HOLE_LO_RANK("hole.lo_rank", FeatureGroup.HOLE),
        HOLE_PAIRED("hole.paired", FeatureGroup.HOLE),
        HOLE_SUITED("hole.suited", FeatureGroup.HOLE),
        HOLE_GAP("hole.gap", FeatureGroup.HOLE),
        HOLE_PREFLOP_STRENGTH("hole.preflop_strength", FeatureGroup.HOLE),
        HOLE_CONNECTED("hole.connected", FeatureGroup.HOLE),

        // 3. Made hand & draws (11)
        HAND_CAT_NORM("hand.cat_norm", FeatureGroup.HAND),
        HAND_GE_ONE_PAIR("hand.ge_one_pair", FeatureGroup.HAND),
        HAND_GE_TWO_PAIR("hand.ge_two_pair", FeatureGroup.HAND),
        HAND_GE_TRIPS("hand.ge_trips", FeatureGroup.HAND),
        HAND_GE_STRAIGHT("hand.ge_straight", FeatureGroup.HAND),
        HAND_GE_FLUSH("hand.ge_flush", FeatureGroup.HAND),
        HAND_GE_FULL_HOUSE("hand.ge_full_house", FeatureGroup.HAND),
        DRAW_FLUSH("draw.flush", FeatureGroup.DRAWS),
        DRAW_STRAIGHT("draw.straight", FeatureGroup.DRAWS),
        HAND_MATCHES_BOARD("hand.matches_board", FeatureGroup.HAND),
        HAND_TOP_PAIR_OR_OVERPAIR("hand.top_pair_or_overpair", FeatureGroup.HAND),

        // 4. Board texture (5)
        BOARD_SIZE_NORM("board.size_norm", FeatureGroup.BOARD),
        BOARD_PAIRED("board.paired", FeatureGroup.BOARD),
        BOARD_MAX_SUIT_NORM("board.max_suit_norm", FeatureGroup.BOARD),
        BOARD_FLUSH_DANGER("board.flush_danger", FeatureGroup.BOARD),
        BOARD_CONNECTED("board.connected", FeatureGroup.BOARD),

        // 5. Monte Carlo equity & EV signals (4)
        MC_EQUITY("mc.equity", FeatureGroup.MC),
        MC_EQUITY_MINUS_POT_ODDS("mc.equity_minus_pot_odds", FeatureGroup.MC),
        MC_EQUITY_TIMES_IN_HAND("mc.equity_times_in_hand", FeatureGroup.MC),
        HAND_TOP_PAIR_GOOD_KICKER("hand.top_pair_good_kicker", FeatureGroup.HAND),

        // 6. Pot, stacks & betting context (11)
        STACK_MY_BB("stack.my_bb", FeatureGroup.POT_STACK),
        POT_BB("pot.bb", FeatureGroup.POT_STACK),
        BET_TO_CALL_BB("bet.to_call_bb", FeatureGroup.POT_STACK),
        BET_POT_ODDS("bet.pot_odds", FeatureGroup.POT_STACK),
        STACK_SPR("stack.spr", FeatureGroup.POT_STACK),
        BET_STREET_CONTRIB_BB("bet.street_contrib_bb", FeatureGroup.POT_STACK),
        LEGAL_CAN_CALL("legal.can_call", FeatureGroup.POT_STACK),
        LEGAL_CAN_AGGRO("legal.can_aggro", FeatureGroup.POT_STACK),
        STACK_SHORT_PUSH_FOLD("stack.short_push_fold", FeatureGroup.POT_STACK),
        BET_PREFLOP_TIER("bet.preflop_tier", FeatureGroup.POT_STACK),
        CONTEXT_WAS_PFA("context.was_pfa", FeatureGroup.POT_STACK),

        // 7. Table & position (4)
        TABLE_IN_HAND_RATIO("table.in_hand_ratio", FeatureGroup.TABLE_POS),
        TABLE_ACTIVE_RATIO("table.active_ratio", FeatureGroup.TABLE_POS),
        POS_DIST_FROM_BTN("pos.dist_from_btn", FeatureGroup.TABLE_POS),
        TABLE_IS_MULTIWAY("table.is_multiway", FeatureGroup.TABLE_POS),

        // 8. Active opponents HUD reads (8)
        OPP_AVG_VPIP("opp.avg_vpip", FeatureGroup.OPP_HUD),
        OPP_AVG_PFR("opp.avg_pfr", FeatureGroup.OPP_HUD),
        OPP_AVG_FLOP_FOLD("opp.avg_flop_fold", FeatureGroup.OPP_HUD),
        OPP_AVG_FLOP_AGGRO("opp.avg_flop_aggro", FeatureGroup.OPP_HUD),
        OPP_AVG_TR_FOLD("opp.avg_turn_river_fold", FeatureGroup.OPP_HUD),
        OPP_AVG_TR_AGGRO("opp.avg_turn_river_aggro", FeatureGroup.OPP_HUD),
        OPP_AVG_WTSD("opp.avg_wtsd", FeatureGroup.OPP_HUD),
        OPP_CONFIDENCE("opp.confidence", FeatureGroup.OPP_HUD);

        final String key;
        final FeatureGroup group;

        Feature(String key, FeatureGroup group) {
            this.key = key;
            this.group = group;
        }
    }

    public static final List<String> CURRENT_FEATURES = Arrays.stream(Feature.values())
            .map(f -> f.key)
            .collect(Collectors.toList());

    public static final int FEATURE_DIM = CURRENT_FEATURES.size();

    /**
     * Schema for legacy v1 models (36 features).
     */
    public static final List<String> V1_FEATURES = Collections.unmodifiableList(Arrays.asList(
            Feature.PHASE_PREFLOP.key, Feature.PHASE_FLOP.key, Feature.PHASE_TURN.key, Feature.PHASE_RIVER.key,
            Feature.HOLE_HI_RANK.key, Feature.HOLE_LO_RANK.key, Feature.HOLE_PAIRED.key, Feature.HOLE_SUITED.key,
            Feature.HOLE_GAP.key, Feature.HOLE_PREFLOP_STRENGTH.key, Feature.HOLE_CONNECTED.key,
            Feature.HAND_CAT_NORM.key, Feature.HAND_GE_ONE_PAIR.key, Feature.HAND_GE_TWO_PAIR.key, Feature.HAND_GE_TRIPS.key,
            Feature.HAND_GE_STRAIGHT.key, Feature.HAND_GE_FLUSH.key, Feature.HAND_GE_FULL_HOUSE.key,
            Feature.DRAW_FLUSH.key, Feature.DRAW_STRAIGHT.key, Feature.HAND_MATCHES_BOARD.key, Feature.HAND_TOP_PAIR_OR_OVERPAIR.key,
            Feature.BOARD_SIZE_NORM.key, Feature.BOARD_PAIRED.key, Feature.BOARD_MAX_SUIT_NORM.key,
            Feature.STACK_MY_BB.key, Feature.POT_BB.key, Feature.BET_TO_CALL_BB.key, Feature.BET_POT_ODDS.key,
            Feature.STACK_SPR.key, Feature.BET_STREET_CONTRIB_BB.key, Feature.LEGAL_CAN_CALL.key, Feature.LEGAL_CAN_AGGRO.key,
            Feature.TABLE_IN_HAND_RATIO.key, Feature.TABLE_ACTIVE_RATIO.key, Feature.POS_DIST_FROM_BTN.key
    ));

    public static final Map<String, List<String>> FEATURE_GROUPS = buildFeatureGroups();

    private static final Map<String, Integer> NAME_TO_INDEX = buildNameToIndex();

    private FeatureExtractor() {
    }

    private static Map<String, List<String>> buildFeatureGroups() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (FeatureGroup fg : FeatureGroup.values()) {
            List<String> keys = Arrays.stream(Feature.values())
                    .filter(feat -> feat.group == fg)
                    .map(feat -> feat.key)
                    .collect(Collectors.toList());
            groups.put(fg.id, keys);
        }
        return Collections.unmodifiableMap(groups);
    }

    private static Map<String, Integer> buildNameToIndex() {
        Map<String, Integer> map = new HashMap<>();
        for (Feature feat : Feature.values()) {
            map.put(feat.key, feat.ordinal());
        }
        return Collections.unmodifiableMap(map);
    }

    public static List<String> resolveFeatures(List<String> selectedGroups) {
        if (selectedGroups == null || selectedGroups.isEmpty()) {
            return CURRENT_FEATURES;
        }
        LinkedHashSet<String> resolved = new LinkedHashSet<>();
        for (String groupId : selectedGroups) {
            List<String> feats = FEATURE_GROUPS.get(groupId);
            if (feats != null) {
                resolved.addAll(feats);
            }
        }
        return resolved.isEmpty() ? CURRENT_FEATURES : Collections.unmodifiableList(new ArrayList<>(resolved));
    }

    public static int[] buildIndexMap(List<String> modelFeatures) {
        int[] map = new int[modelFeatures.size()];
        for (int i = 0; i < modelFeatures.size(); i++) {
            map[i] = NAME_TO_INDEX.getOrDefault(modelFeatures.get(i), -1);
        }
        return map;
    }

    public static float[] project(float[] allFeatures, int[] indexMap) {
        if (indexMap.length == allFeatures.length) {
            boolean identity = true;
            for (int i = 0; i < indexMap.length; i++) {
                if (indexMap[i] != i) {
                    identity = false;
                    break;
                }
            }
            if (identity) return allFeatures;
        }
        float[] out = new float[indexMap.length];
        for (int i = 0; i < indexMap.length; i++) {
            int srcIdx = indexMap[i];
            out[i] = (srcIdx >= 0 && srcIdx < allFeatures.length) ? allFeatures[srcIdx] : 0f;
        }
        return out;
    }

    public static float[] extract(PlayerView view, boolean wasPreflopAggressor, int mcTrials) {
        float[] f = new float[FEATURE_DIM];
        extractCore(view, wasPreflopAggressor, mcTrials, f);
        return f;
    }

    public static float[] extract(
            PlayerView view,
            boolean wasPreflopAggressor,
            int mcTrials,
            OpponentTracker.OpponentSummary opp
    ) {
        float[] f = extract(view, wasPreflopAggressor, mcTrials);
        writeOpponentHudFeatures(f, opp);
        return f;
    }

    private static void extractCore(PlayerView view, boolean wasPreflopAggressor, int mcTrials, float[] f) {
        writePhaseFeatures(f, view.phase());
        HoleSummary holeSummary = writeHoleFeatures(f, view.myHoleCards());
        boolean topPairGoodKicker = writeMadeHandAndDrawFeatures(
                f, view.myHoleCards(), view.communityCards(), holeSummary
        );
        writeBoardFeatures(f, view.communityCards());
        writeEquityAndBettingFeatures(
                f, view, holeSummary.preflopStrength(), topPairGoodKicker, wasPreflopAggressor, mcTrials
        );
        writePositionFeatures(f, view);
    }

    private static void writePhaseFeatures(float[] f, GamePhase phase) {
        f[Feature.PHASE_PREFLOP.ordinal()] = phase == GamePhase.PRE_FLOP ? 1f : 0f;
        f[Feature.PHASE_FLOP.ordinal()] = phase == GamePhase.FLOP ? 1f : 0f;
        f[Feature.PHASE_TURN.ordinal()] = phase == GamePhase.TURN ? 1f : 0f;
        f[Feature.PHASE_RIVER.ordinal()] = phase == GamePhase.RIVER ? 1f : 0f;
    }

    private record HoleSummary(int hiRank, boolean paired, float preflopStrength) {
    }

    private static HoleSummary writeHoleFeatures(float[] f, List<Card> hole) {
        int hi = 2, lo = 2;
        boolean paired = false, suited = false;
        float preflopStr = FALLBACK_PREFLOP_STR;
        if (hole.size() >= 2) {
            Card c1 = hole.get(0);
            Card c2 = hole.get(1);
            int r1 = c1.rank().value();
            int r2 = c2.rank().value();
            hi = Math.max(r1, r2);
            lo = Math.min(r1, r2);
            paired = r1 == r2;
            suited = c1.suit() == c2.suit();
            preflopStr = (float) PokerMath.evaluatePreflopStrength(c1, c2);
        }
        int gap = hi - lo;
        f[Feature.HOLE_HI_RANK.ordinal()] = (hi - RANK_OFFSET) / RANK_SPAN;
        f[Feature.HOLE_LO_RANK.ordinal()] = (lo - RANK_OFFSET) / RANK_SPAN;
        f[Feature.HOLE_PAIRED.ordinal()] = paired ? 1f : 0f;
        f[Feature.HOLE_SUITED.ordinal()] = suited ? 1f : 0f;
        f[Feature.HOLE_GAP.ordinal()] = gap / RANK_SPAN;
        f[Feature.HOLE_PREFLOP_STRENGTH.ordinal()] = preflopStr;
        f[Feature.HOLE_CONNECTED.ordinal()] = (!paired && gap <= CONNECTED_MAX_GAP) ? 1f : 0f;
        return new HoleSummary(hi, paired, preflopStr);
    }

    private static boolean writeMadeHandAndDrawFeatures(
            float[] f, List<Card> hole, List<Card> board, HoleSummary holeSummary
    ) {
        HandCategory cat = evaluateCategory(hole, board);
        f[Feature.HAND_CAT_NORM.ordinal()] = cat.ordinal() / HAND_CATEGORY_MAX_ORDINAL;
        f[Feature.HAND_GE_ONE_PAIR.ordinal()] = cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() ? 1f : 0f;
        f[Feature.HAND_GE_TWO_PAIR.ordinal()] = cat.ordinal() >= HandCategory.TWO_PAIR.ordinal() ? 1f : 0f;
        f[Feature.HAND_GE_TRIPS.ordinal()] = cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() ? 1f : 0f;
        f[Feature.HAND_GE_STRAIGHT.ordinal()] = cat.ordinal() >= HandCategory.STRAIGHT.ordinal() ? 1f : 0f;
        f[Feature.HAND_GE_FLUSH.ordinal()] = cat.ordinal() >= HandCategory.FLUSH.ordinal() ? 1f : 0f;
        f[Feature.HAND_GE_FULL_HOUSE.ordinal()] = cat.ordinal() >= HandCategory.FULL_HOUSE.ordinal() ? 1f : 0f;

        boolean flushDraw = false;
        boolean straightDraw = false;
        if (!board.isEmpty() && board.size() < 5 && hole.size() >= 2) {
            List<Card> combined = new ArrayList<>(hole.size() + board.size());
            combined.addAll(hole);
            combined.addAll(board);
            flushDraw = PokerMath.hasFlushDraw(combined);
            straightDraw = PokerMath.hasStraightDraw(combined);
        }
        f[Feature.DRAW_FLUSH.ordinal()] = flushDraw ? 1f : 0f;
        f[Feature.DRAW_STRAIGHT.ordinal()] = straightDraw ? 1f : 0f;

        boolean matchesBoard = false;
        boolean topPairOrOverpair = false;
        boolean topPairGoodKicker = false;
        if (!board.isEmpty() && hole.size() >= 2) {
            int maxBoardRank = 0;
            for (Card b : board) maxBoardRank = Math.max(maxBoardRank, b.rank().value());
            for (Card h : hole) {
                for (Card b : board) {
                    if (h.rank().value() == b.rank().value()) {
                        matchesBoard = true;
                        if (h.rank().value() == maxBoardRank) {
                            topPairOrOverpair = true;
                            int kicker = (h == hole.get(0)) ? hole.get(1).rank().value() : hole.get(0).rank().value();
                            if (kicker >= GOOD_KICKER_MIN_RANK) topPairGoodKicker = true;
                        }
                    }
                }
            }
            if (holeSummary.paired() && holeSummary.hiRank() > maxBoardRank) {
                topPairOrOverpair = true;
                topPairGoodKicker = true;
            }
        }
        f[Feature.HAND_MATCHES_BOARD.ordinal()] = matchesBoard ? 1f : 0f;
        f[Feature.HAND_TOP_PAIR_OR_OVERPAIR.ordinal()] = topPairOrOverpair ? 1f : 0f;
        return topPairGoodKicker;
    }

    private static HandCategory evaluateCategory(List<Card> hole, List<Card> board) {
        if (hole.isEmpty()) return HandCategory.HIGH_CARD;
        if (hole.size() + board.size() >= 5) {
            List<Card> combined = new ArrayList<>(hole.size() + board.size());
            combined.addAll(hole);
            combined.addAll(board);
            HandRank rank = HandEvaluator.evaluate(combined);
            return rank.category();
        }
        var cur = HandEvaluator.evaluateCurrentHand(hole, board);
        return cur != null ? cur.category() : HandCategory.HIGH_CARD;
    }

    private static void writeBoardFeatures(float[] f, List<Card> board) {
        int maxSuit = PokerMath.maxSuitCount(board);
        f[Feature.BOARD_SIZE_NORM.ordinal()] = board.size() / MAX_BOARD_CARDS;
        f[Feature.BOARD_PAIRED.ordinal()] = PokerMath.isBoardPaired(board) ? 1f : 0f;
        f[Feature.BOARD_MAX_SUIT_NORM.ordinal()] = maxSuit / MAX_BOARD_CARDS;
        f[Feature.BOARD_FLUSH_DANGER.ordinal()] = maxSuit >= FLUSH_DANGER_SUIT_COUNT ? 1f : 0f;
        f[Feature.BOARD_CONNECTED.ordinal()] = PokerMath.isBoardConnected(board) ? 1f : 0f;
    }

    private static void writeEquityAndBettingFeatures(
            float[] f, PlayerView view, float preflopStr,
            boolean topPairGoodKicker, boolean wasPreflopAggressor, int mcTrials
    ) {
        int maxSeats = Math.max(2, view.config().maxSeats());
        int inHand = PokerMath.countPlayersInHand(view);
        int oppCount = Math.max(1, inHand - 1);

        double bb = Math.max(1.0, view.config().bigBlind());
        SeatView me = PokerMath.findSeat(view, view.viewerPlayerId());
        long myStack = me != null ? me.stack() : 0L;
        long myStreetContrib = me != null ? me.streetContribution() : 0L;
        LegalActions legal = view.legalActions();
        long toCall = legal.canCall() ? legal.callAmount() : 0L;
        double pot = Math.max(1.0, view.totalPot());
        float potOdds = toCall > 0 ? (float) (toCall / (pot + toCall)) : 0f;

        List<Card> hole = view.myHoleCards();
        List<Card> board = view.communityCards();
        float equity = (board.size() >= 3 && hole.size() >= 2 && mcTrials > 0)
                ? (float) PokerMath.estimateEquity(hole, board, oppCount, mcTrials, ThreadLocalRandom.current())
                : preflopStr;

        f[Feature.MC_EQUITY.ordinal()] = equity;
        f[Feature.MC_EQUITY_MINUS_POT_ODDS.ordinal()] = equity - potOdds;
        f[Feature.MC_EQUITY_TIMES_IN_HAND.ordinal()] = equity * (inHand / (float) maxSeats);
        f[Feature.HAND_TOP_PAIR_GOOD_KICKER.ordinal()] = topPairGoodKicker ? 1f : 0f;

        double effStackBb = (myStack + myStreetContrib) / bb;
        double curBetBb = view.currentBet() / bb;
        float betTier = curBetBb <= PREFLOP_TIER_UNOPENED_BB ? 0f
                : (curBetBb <= PREFLOP_TIER_OPEN_BB ? 0.33f
                : (curBetBb <= PREFLOP_TIER_3BET_BB ? 0.66f : 1.0f));

        f[Feature.STACK_MY_BB.ordinal()] = (float) (Math.min(MAX_STACK_POT_BB_NORM, myStack / bb) / MAX_STACK_POT_BB_NORM);
        f[Feature.POT_BB.ordinal()] = (float) (Math.min(MAX_STACK_POT_BB_NORM, pot / bb) / MAX_STACK_POT_BB_NORM);
        f[Feature.BET_TO_CALL_BB.ordinal()] = (float) (Math.min(MAX_BET_BB_NORM, toCall / bb) / MAX_BET_BB_NORM);
        f[Feature.BET_POT_ODDS.ordinal()] = potOdds;
        f[Feature.STACK_SPR.ordinal()] = (float) (Math.min(MAX_SPR_NORM, myStack / Math.max(bb, pot)) / MAX_SPR_NORM);
        f[Feature.BET_STREET_CONTRIB_BB.ordinal()] = (float) (Math.min(MAX_BET_BB_NORM, myStreetContrib / bb) / MAX_BET_BB_NORM);
        f[Feature.LEGAL_CAN_CALL.ordinal()] = legal.canCall() ? 1f : 0f;
        f[Feature.LEGAL_CAN_AGGRO.ordinal()] = (legal.canBet() || legal.canRaise()) ? 1f : 0f;
        f[Feature.STACK_SHORT_PUSH_FOLD.ordinal()] = effStackBb <= SHORT_STACK_PUSH_FOLD_BB ? 1f : 0f;
        f[Feature.BET_PREFLOP_TIER.ordinal()] = betTier;
        f[Feature.CONTEXT_WAS_PFA.ordinal()] = wasPreflopAggressor ? 1f : 0f;
    }

    private static void writePositionFeatures(float[] f, PlayerView view) {
        int maxSeats = Math.max(2, view.config().maxSeats());
        int inHand = 0, active = 0;
        for (SeatView s : view.seats()) {
            if (s.status() == PlayerStatus.ACTIVE) {
                active++;
                inHand++;
            } else if (s.status() == PlayerStatus.ALL_IN) {
                inHand++;
            }
        }
        SeatView me = PokerMath.findSeat(view, view.viewerPlayerId());
        int mySeatIdx = me != null ? me.seatIndex() : 0;
        int distFromBtn = Math.floorMod(mySeatIdx - Math.max(0, view.buttonSeat()), maxSeats);
        f[Feature.TABLE_IN_HAND_RATIO.ordinal()] = inHand / (float) maxSeats;
        f[Feature.TABLE_ACTIVE_RATIO.ordinal()] = active / (float) maxSeats;
        f[Feature.POS_DIST_FROM_BTN.ordinal()] = distFromBtn / (float) Math.max(1, maxSeats - 1);
        f[Feature.TABLE_IS_MULTIWAY.ordinal()] = inHand >= 3 ? 1f : 0f;
    }

    private static void writeOpponentHudFeatures(float[] f, OpponentTracker.OpponentSummary opp) {
        OpponentTracker.OpponentSummary o = opp != null ? opp : OpponentTracker.OpponentSummary.NEUTRAL;
        f[Feature.OPP_AVG_VPIP.ordinal()] = o.avgVpip();
        f[Feature.OPP_AVG_PFR.ordinal()] = o.avgPfr();
        f[Feature.OPP_AVG_FLOP_FOLD.ordinal()] = o.avgFlopFold();
        f[Feature.OPP_AVG_FLOP_AGGRO.ordinal()] = o.avgFlopAggro();
        f[Feature.OPP_AVG_TR_FOLD.ordinal()] = o.avgTrFold();
        f[Feature.OPP_AVG_TR_AGGRO.ordinal()] = o.avgTrAggro();
        f[Feature.OPP_AVG_WTSD.ordinal()] = o.avgWtsd();
        f[Feature.OPP_CONFIDENCE.ordinal()] = o.confidence();
    }

    public static boolean[] legalActionMask(PlayerView view, boolean allowDeepAllIn) {
        LegalActions legal = view.legalActions();
        boolean[] mask = new boolean[ACTION_COUNT];

        mask[BUCKET_FOLD] = legal.canFold() && !legal.canCheck();
        mask[BUCKET_PASSIVE] = legal.canCheck() || legal.canCall();
        boolean canAggro = legal.canBet() || legal.canRaise();
        mask[BUCKET_RAISE_SMALL] = canAggro;
        mask[BUCKET_RAISE_MEDIUM] = canAggro;
        mask[BUCKET_RAISE_LARGE] = canAggro;

        if (allowDeepAllIn) {
            mask[BUCKET_ALL_IN] = legal.canAllIn();
        } else {
            SeatView me = PokerMath.findSeat(view, view.viewerPlayerId());
            long myStack = me != null ? me.stack() : 0L;
            long pot = Math.max(view.config().bigBlind(), view.totalPot());
            long toCall = legal.canCall() ? legal.callAmount() : 0L;
            boolean shortSpr = myStack <= pot * ALL_IN_SHORT_SPR_MULT;
            boolean bigFacingBet = myStack > 0 && toCall >= myStack * ALL_IN_BIG_CALL_STACK_RATIO;
            mask[BUCKET_ALL_IN] = legal.canAllIn() && (!canAggro || shortSpr || bigFacingBet);
        }

        boolean any = false;
        for (boolean b : mask) {
            if (b) {
                any = true;
                break;
            }
        }
        if (!any) mask[BUCKET_PASSIVE] = true;
        return mask;
    }

    public static PlayerAction toPlayerAction(String playerId, int actionIdx, PlayerView view) {
        LegalActions legal = view.legalActions();
        long pot = Math.max(view.config().bigBlind(), view.totalPot());

        return switch (actionIdx) {
            case BUCKET_FOLD -> legal.canFold() ? PlayerAction.fold(playerId) : passiveFallback(playerId, legal);
            case BUCKET_RAISE_SMALL -> aggroAction(playerId, legal, pot, view.currentBet(), SIZING_SMALL_POT_FRAC);
            case BUCKET_RAISE_MEDIUM -> aggroAction(playerId, legal, pot, view.currentBet(), SIZING_MEDIUM_POT_FRAC);
            case BUCKET_RAISE_LARGE -> aggroAction(playerId, legal, pot, view.currentBet(), SIZING_LARGE_POT_FRAC);
            case BUCKET_ALL_IN -> legal.canAllIn() ? PlayerAction.allIn(playerId) : passiveFallback(playerId, legal);
            // BUCKET_PASSIVE (1) and fallback
            default -> passiveFallback(playerId, legal);
        };
    }

    public static int mapActionToBucket(PlayerAction action, PlayerView view) {
        if (action.type() == ActionType.FOLD) return BUCKET_FOLD;
        if (action.type() == ActionType.CHECK || action.type() == ActionType.CALL) return BUCKET_PASSIVE;
        if (action.type() == ActionType.ALL_IN) return BUCKET_ALL_IN;

        double pot = Math.max(1.0, view.totalPot() + view.currentBet());
        double ratio = action.amount() / pot;
        if (ratio < BUCKET_SMALL_MAX_RATIO) return BUCKET_RAISE_SMALL;
        if (ratio < BUCKET_MEDIUM_MAX_RATIO) return BUCKET_RAISE_MEDIUM;
        return BUCKET_RAISE_LARGE;
    }

    private static PlayerAction aggroAction(String playerId, LegalActions legal, long pot, long currentBet, double potFraction) {
        if (legal.canBet()) {
            long target = PokerMath.clamp(Math.round(pot * potFraction), legal.minBet(), legal.maxBet());
            return PlayerAction.bet(playerId, target);
        }
        if (legal.canRaise()) {
            long desired = Math.round(currentBet + pot * potFraction);
            long target = PokerMath.clamp(desired, legal.minRaise(), legal.maxRaise());
            return PlayerAction.raise(playerId, target);
        }
        return passiveFallback(playerId, legal);
    }

    private static PlayerAction passiveFallback(String playerId, LegalActions legal) {
        if (legal.canCheck()) return PlayerAction.check(playerId);
        if (legal.canCall()) return PlayerAction.call(playerId);
        if (legal.canAllIn()) return PlayerAction.allIn(playerId);
        return PlayerAction.fold(playerId);
    }
}