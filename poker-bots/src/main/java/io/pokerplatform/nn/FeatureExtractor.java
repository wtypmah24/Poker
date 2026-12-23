package io.pokerplatform.nn;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.card.Suit;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Именованный экстрактор признаков с поддержкой произвольного числа версий моделей:
 * каждая модель хранит свой список имён признаков, а экстрактор проецирует текущее состояние на него.
 */
public final class FeatureExtractor {
    public static final int ACTION_COUNT = 6;
    public static final String[] ACTION_LABELS = {
            "Fold", "Check/Call", "Bet/Raise S", "Bet/Raise M", "Bet/Raise L", "All-In"
    };

    public static final List<String> CURRENT_FEATURES = List.of(
            // 1. Улица (4)
            "phase.preflop", "phase.flop", "phase.turn", "phase.river",
            // 2. Карманные карты (7)
            "hole.hi_rank", "hole.lo_rank", "hole.paired", "hole.suited",
            "hole.gap", "hole.preflop_strength", "hole.connected",
            // 3. Текущая рука и дро (11)
            "hand.cat_norm", "hand.ge_one_pair", "hand.ge_two_pair", "hand.ge_trips",
            "hand.ge_straight", "hand.ge_flush", "hand.ge_full_house",
            "draw.flush", "draw.straight", "hand.matches_board", "hand.top_pair_or_overpair",
            // 4. Текстура доски (5)
            "board.size_norm", "board.paired", "board.max_suit_norm",
            "board.flush_danger", "board.connected",
            // 5. Monte Carlo эквити и EV-сигналы (4)
            "mc.equity", "mc.equity_minus_pot_odds", "mc.equity_times_in_hand", "hand.top_pair_good_kicker",
            // 6. Банк, стеки и контекст торгов (11)
            "stack.my_bb", "pot.bb", "bet.to_call_bb", "bet.pot_odds",
            "stack.spr", "bet.street_contrib_bb", "legal.can_call", "legal.can_aggro",
            "stack.short_push_fold", "bet.preflop_tier", "context.was_pfa",
            // 7. Позиция и стол (4)
            "table.in_hand_ratio", "table.active_ratio", "pos.dist_from_btn", "table.is_multiway",
            // 8. HUD активных оппонентов: префлоп + постфлоп (8)
            "opp.avg_vpip", "opp.avg_pfr", "opp.avg_flop_fold", "opp.avg_flop_aggro",
            "opp.avg_turn_river_fold", "opp.avg_turn_river_aggro", "opp.avg_wtsd", "opp.confidence"
    );

    public static final int FEATURE_DIM = CURRENT_FEATURES.size();

    /**
     * Схема первых моделей (v1, 36 признаков).
     */
    public static final List<String> V1_FEATURES = List.of(
            "phase.preflop", "phase.flop", "phase.turn", "phase.river",
            "hole.hi_rank", "hole.lo_rank", "hole.paired", "hole.suited",
            "hole.gap", "hole.preflop_strength", "hole.connected",
            "hand.cat_norm", "hand.ge_one_pair", "hand.ge_two_pair", "hand.ge_trips",
            "hand.ge_straight", "hand.ge_flush", "hand.ge_full_house",
            "draw.flush", "draw.straight", "hand.matches_board", "hand.top_pair_or_overpair",
            "board.size_norm", "board.paired", "board.max_suit_norm",
            "stack.my_bb", "pot.bb", "bet.to_call_bb", "bet.pot_odds",
            "stack.spr", "bet.street_contrib_bb", "legal.can_call", "legal.can_aggro",
            "table.in_hand_ratio", "table.active_ratio", "pos.dist_from_btn"
    );

    public static final Map<String, List<String>> FEATURE_GROUPS = buildFeatureGroups();

    private static Map<String, List<String>> buildFeatureGroups() {
        Map<String, List<String>> groups = new java.util.LinkedHashMap<>();
        groups.put("phase", List.of("phase.preflop", "phase.flop", "phase.turn", "phase.river"));
        groups.put("hole", List.of(
                "hole.hi_rank", "hole.lo_rank", "hole.paired", "hole.suited",
                "hole.gap", "hole.preflop_strength", "hole.connected"
        ));
        groups.put("hand", List.of(
                "hand.cat_norm", "hand.ge_one_pair", "hand.ge_two_pair", "hand.ge_trips",
                "hand.ge_straight", "hand.ge_flush", "hand.ge_full_house",
                "hand.matches_board", "hand.top_pair_or_overpair", "hand.top_pair_good_kicker"
        ));
        groups.put("draws", List.of("draw.flush", "draw.straight"));
        groups.put("board", List.of(
                "board.size_norm", "board.paired", "board.max_suit_norm",
                "board.flush_danger", "board.connected"
        ));
        groups.put("mc", List.of("mc.equity", "mc.equity_minus_pot_odds", "mc.equity_times_in_hand"));
        groups.put("pot_stack", List.of(
                "stack.my_bb", "pot.bb", "bet.to_call_bb", "bet.pot_odds",
                "stack.spr", "bet.street_contrib_bb", "legal.can_call", "legal.can_aggro",
                "stack.short_push_fold", "bet.preflop_tier", "context.was_pfa"
        ));
        groups.put("table_pos", List.of(
                "table.in_hand_ratio", "table.active_ratio", "pos.dist_from_btn", "table.is_multiway"
        ));
        groups.put("opp_hud", List.of(
                "opp.avg_vpip", "opp.avg_pfr", "opp.avg_flop_fold", "opp.avg_flop_aggro",
                "opp.avg_turn_river_fold", "opp.avg_turn_river_aggro", "opp.avg_wtsd", "opp.confidence"
        ));
        return java.util.Collections.unmodifiableMap(groups);
    }

    public static List<String> resolveFeatures(List<String> selectedGroups) {
        if (selectedGroups == null || selectedGroups.isEmpty()) {
            return CURRENT_FEATURES;
        }
        java.util.LinkedHashSet<String> resolved = new java.util.LinkedHashSet<>();
        for (String groupId : selectedGroups) {
            List<String> feats = FEATURE_GROUPS.get(groupId);
            if (feats != null) {
                resolved.addAll(feats);
            }
        }
        return resolved.isEmpty() ? CURRENT_FEATURES : List.copyOf(resolved);
    }

    private static final Map<String, Integer> NAME_TO_INDEX = new HashMap<>();

    static {
        for (int i = 0; i < CURRENT_FEATURES.size(); i++) {
            NAME_TO_INDEX.put(CURRENT_FEATURES.get(i), i);
        }
    }

    private FeatureExtractor() {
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

//    public static float[] extract(PlayerView view) {
//        return extract(view, false, 160);
//    }

    public static float[] extract(PlayerView view, boolean wasPreflopAggressor, int mcTrials) {
        float[] f = new float[FEATURE_DIM];
        int idx = 0;

        // 1. Улица (4)
        GamePhase phase = view.phase();
        f[idx++] = phase == GamePhase.PRE_FLOP ? 1f : 0f;
        f[idx++] = phase == GamePhase.FLOP ? 1f : 0f;
        f[idx++] = phase == GamePhase.TURN ? 1f : 0f;
        f[idx++] = phase == GamePhase.RIVER ? 1f : 0f;

        // 2. Карманные карты (7)
        List<Card> hole = view.myHoleCards();
        int hi = 2, lo = 2;
        boolean paired = false, suited = false;
        float preflopStr = 0.25f;
        if (hole.size() >= 2) {
            Card c1 = hole.get(0);
            Card c2 = hole.get(1);
            int r1 = c1.rank().value();
            int r2 = c2.rank().value();
            hi = Math.max(r1, r2);
            lo = Math.min(r1, r2);
            paired = r1 == r2;
            suited = c1.suit() == c2.suit();
            preflopStr = (float) evaluatePreflopStrength(c1, c2);
        }
        int gap = hi - lo;
        f[idx++] = (hi - 2) / 12f;
        f[idx++] = (lo - 2) / 12f;
        f[idx++] = paired ? 1f : 0f;
        f[idx++] = suited ? 1f : 0f;
        f[idx++] = gap / 12f;
        f[idx++] = preflopStr;
        f[idx++] = (!paired && gap <= 2) ? 1f : 0f;

        // 3. Текущая рука и дро (11)
        List<Card> board = view.communityCards();
        HandCategory cat = HandCategory.HIGH_CARD;
        if (!hole.isEmpty()) {
            if (hole.size() + board.size() >= 5) {
                List<Card> combined = new ArrayList<>(hole.size() + board.size());
                combined.addAll(hole);
                combined.addAll(board);
                HandRank rank = HandEvaluator.evaluate(combined);
                cat = rank.category();
            } else {
                var cur = HandEvaluator.evaluateCurrentHand(hole, board);
                if (cur != null) cat = cur.category();
            }
        }
        f[idx++] = cat.ordinal() / 9f;
        f[idx++] = cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.TWO_PAIR.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.STRAIGHT.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.FLUSH.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.FULL_HOUSE.ordinal() ? 1f : 0f;

        boolean flushDraw = false;
        boolean straightDraw = false;
        if (!board.isEmpty() && board.size() < 5 && hole.size() >= 2) {
            List<Card> combined = new ArrayList<>(hole.size() + board.size());
            combined.addAll(hole);
            combined.addAll(board);
            flushDraw = hasFlushDraw(combined);
            straightDraw = hasStraightDraw(combined);
        }
        f[idx++] = flushDraw ? 1f : 0f;
        f[idx++] = straightDraw ? 1f : 0f;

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
                            if (kicker >= 10) topPairGoodKicker = true;
                        }
                    }
                }
            }
            if (paired && hi > maxBoardRank) {
                topPairOrOverpair = true;
                topPairGoodKicker = true;
            }
        }
        f[idx++] = matchesBoard ? 1f : 0f;
        f[idx++] = topPairOrOverpair ? 1f : 0f;

        // 4. Текстура доски (5)
        int maxSuit = maxSuitCount(board);
        f[idx++] = board.size() / 5f;
        f[idx++] = isBoardPaired(board) ? 1f : 0f;
        f[idx++] = maxSuit / 5f;
        f[idx++] = maxSuit >= 3 ? 1f : 0f;
        f[idx++] = isBoardConnected(board) ? 1f : 0f;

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
        int oppCount = Math.max(1, inHand - 1);

        double bb = Math.max(1.0, view.config().bigBlind());
        SeatView me = findViewerSeat(view);
        long myStack = me != null ? me.stack() : 0L;
        long myStreetContrib = me != null ? me.streetContribution() : 0L;
        LegalActions legal = view.legalActions();
        long toCall = legal.canCall() ? legal.callAmount() : 0L;
        double pot = Math.max(1.0, view.totalPot());
        float potOdds = toCall > 0 ? (float) (toCall / (pot + toCall)) : 0f;

        // 5. Monte Carlo эквити и EV-сигналы (4)
        float equity = (board.size() >= 3 && hole.size() >= 2 && mcTrials > 0)
                ? estimateQuickEquity(hole, board, oppCount, mcTrials)
                : preflopStr;
        f[idx++] = equity;
        f[idx++] = equity - potOdds;
        f[idx++] = equity * (inHand / (float) maxSeats);
        f[idx++] = topPairGoodKicker ? 1f : 0f;

        // 6. Банк, стеки и контекст торгов (11)
        double effStackBB = (myStack + myStreetContrib) / bb;
        double curBetBB = view.currentBet() / bb;
        float betTier = curBetBB <= 1.0 ? 0f : (curBetBB <= 3.5 ? 0.33f : (curBetBB <= 8.0 ? 0.66f : 1.0f));

        f[idx++] = (float) Math.min(200.0, myStack / bb) / 200f;
        f[idx++] = (float) Math.min(200.0, pot / bb) / 200f;
        f[idx++] = (float) Math.min(100.0, toCall / bb) / 100f;
        f[idx++] = potOdds;
        f[idx++] = (float) Math.min(20.0, myStack / Math.max(bb, pot)) / 20f;
        f[idx++] = (float) Math.min(100.0, myStreetContrib / bb) / 100f;
        f[idx++] = legal.canCall() ? 1f : 0f;
        f[idx++] = (legal.canBet() || legal.canRaise()) ? 1f : 0f;
        f[idx++] = effStackBB <= 15.0 ? 1f : 0f;
        f[idx++] = betTier;
        f[idx++] = wasPreflopAggressor ? 1f : 0f;

        // 7. Позиция и стол (4)
        int mySeatIdx = me != null ? me.seatIndex() : 0;
        int distFromBtn = Math.floorMod(mySeatIdx - Math.max(0, view.buttonSeat()), maxSeats);
        f[idx++] = inHand / (float) maxSeats;
        f[idx++] = active / (float) maxSeats;
        f[idx++] = distFromBtn / (float) Math.max(1, maxSeats - 1);
        f[idx++] = inHand >= 3 ? 1f : 0f;

        return f;
    }

    public static float[] extract(
            PlayerView view,
            boolean wasPreflopAggressor,
            int mcTrials,
            OpponentTracker.OpponentSummary opp
    ) {
        float[] f = new float[FEATURE_DIM];
        int idx = 0;

        // 1. Улица (4)
        GamePhase phase = view.phase();
        f[idx++] = phase == GamePhase.PRE_FLOP ? 1f : 0f;
        f[idx++] = phase == GamePhase.FLOP ? 1f : 0f;
        f[idx++] = phase == GamePhase.TURN ? 1f : 0f;
        f[idx++] = phase == GamePhase.RIVER ? 1f : 0f;

        // 2. Карманные карты (7)
        List<Card> hole = view.myHoleCards();
        int hi = 2, lo = 2;
        boolean paired = false, suited = false;
        float preflopStr = 0.25f;
        if (hole.size() >= 2) {
            Card c1 = hole.get(0);
            Card c2 = hole.get(1);
            int r1 = c1.rank().value();
            int r2 = c2.rank().value();
            hi = Math.max(r1, r2);
            lo = Math.min(r1, r2);
            paired = r1 == r2;
            suited = c1.suit() == c2.suit();
            preflopStr = (float) evaluatePreflopStrength(c1, c2);
        }
        int gap = hi - lo;
        f[idx++] = (hi - 2) / 12f;
        f[idx++] = (lo - 2) / 12f;
        f[idx++] = paired ? 1f : 0f;
        f[idx++] = suited ? 1f : 0f;
        f[idx++] = gap / 12f;
        f[idx++] = preflopStr;
        f[idx++] = (!paired && gap <= 2) ? 1f : 0f;

        // 3. Текущая рука и дро (11)
        List<Card> board = view.communityCards();
        HandCategory cat = HandCategory.HIGH_CARD;
        if (!hole.isEmpty()) {
            if (hole.size() + board.size() >= 5) {
                List<Card> combined = new ArrayList<>(hole.size() + board.size());
                combined.addAll(hole);
                combined.addAll(board);
                HandRank rank = HandEvaluator.evaluate(combined);
                cat = rank.category();
            } else {
                var cur = HandEvaluator.evaluateCurrentHand(hole, board);
                if (cur != null) cat = cur.category();
            }
        }
        f[idx++] = cat.ordinal() / 9f;
        f[idx++] = cat.ordinal() >= HandCategory.ONE_PAIR.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.TWO_PAIR.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.STRAIGHT.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.FLUSH.ordinal() ? 1f : 0f;
        f[idx++] = cat.ordinal() >= HandCategory.FULL_HOUSE.ordinal() ? 1f : 0f;

        boolean flushDraw = false;
        boolean straightDraw = false;
        if (!board.isEmpty() && board.size() < 5 && hole.size() >= 2) {
            List<Card> combined = new ArrayList<>(hole.size() + board.size());
            combined.addAll(hole);
            combined.addAll(board);
            flushDraw = hasFlushDraw(combined);
            straightDraw = hasStraightDraw(combined);
        }
        f[idx++] = flushDraw ? 1f : 0f;
        f[idx++] = straightDraw ? 1f : 0f;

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
                            if (kicker >= 10) topPairGoodKicker = true;
                        }
                    }
                }
            }
            if (paired && hi > maxBoardRank) {
                topPairOrOverpair = true;
                topPairGoodKicker = true;
            }
        }
        f[idx++] = matchesBoard ? 1f : 0f;
        f[idx++] = topPairOrOverpair ? 1f : 0f;

        // 4. Текстура доски (5)
        int maxSuit = maxSuitCount(board);
        f[idx++] = board.size() / 5f;
        f[idx++] = isBoardPaired(board) ? 1f : 0f;
        f[idx++] = maxSuit / 5f;
        f[idx++] = maxSuit >= 3 ? 1f : 0f;
        f[idx++] = isBoardConnected(board) ? 1f : 0f;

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
        int oppCount = Math.max(1, inHand - 1);

        double bb = Math.max(1.0, view.config().bigBlind());
        SeatView me = findViewerSeat(view);
        long myStack = me != null ? me.stack() : 0L;
        long myStreetContrib = me != null ? me.streetContribution() : 0L;
        LegalActions legal = view.legalActions();
        long toCall = legal.canCall() ? legal.callAmount() : 0L;
        double pot = Math.max(1.0, view.totalPot());
        float potOdds = toCall > 0 ? (float) (toCall / (pot + toCall)) : 0f;

        // 5. Monte Carlo эквити и EV-сигналы (4)
        float equity = (board.size() >= 3 && hole.size() >= 2 && mcTrials > 0)
                ? estimateQuickEquity(hole, board, oppCount, mcTrials)
                : preflopStr;
        f[idx++] = equity;
        f[idx++] = equity - potOdds;
        f[idx++] = equity * (inHand / (float) maxSeats);
        f[idx++] = topPairGoodKicker ? 1f : 0f;

        // 6. Банк, стеки и контекст торгов (11)
        double effStackBB = (myStack + myStreetContrib) / bb;
        double curBetBB = view.currentBet() / bb;
        float betTier = curBetBB <= 1.0 ? 0f : (curBetBB <= 3.5 ? 0.33f : (curBetBB <= 8.0 ? 0.66f : 1.0f));

        f[idx++] = (float) Math.min(200.0, myStack / bb) / 200f;
        f[idx++] = (float) Math.min(200.0, pot / bb) / 200f;
        f[idx++] = (float) Math.min(100.0, toCall / bb) / 100f;
        f[idx++] = potOdds;
        f[idx++] = (float) Math.min(20.0, myStack / Math.max(bb, pot)) / 20f;
        f[idx++] = (float) Math.min(100.0, myStreetContrib / bb) / 100f;
        f[idx++] = legal.canCall() ? 1f : 0f;
        f[idx++] = (legal.canBet() || legal.canRaise()) ? 1f : 0f;
        f[idx++] = effStackBB <= 15.0 ? 1f : 0f;
        f[idx++] = betTier;
        f[idx++] = wasPreflopAggressor ? 1f : 0f;

        // 7. Позиция и стол (4)
        int mySeatIdx = me != null ? me.seatIndex() : 0;
        int distFromBtn = Math.floorMod(mySeatIdx - Math.max(0, view.buttonSeat()), maxSeats);
        f[idx++] = inHand / (float) maxSeats;
        f[idx++] = active / (float) maxSeats;
        f[idx++] = distFromBtn / (float) Math.max(1, maxSeats - 1);
        f[idx++] = inHand >= 3 ? 1f : 0f;

        // 8. HUD активных оппонентов (8)
        OpponentTracker.OpponentSummary o = opp != null ? opp : OpponentTracker.OpponentSummary.NEUTRAL;
        f[idx++] = o.avgVpip();
        f[idx++] = o.avgPfr();
        f[idx++] = o.avgFlopFold();
        f[idx++] = o.avgFlopAggro();
        f[idx++] = o.avgTrFold();
        f[idx++] = o.avgTrAggro();
        f[idx++] = o.avgWtsd();
        f[idx++] = o.confidence();

        return f;
    }

    public static boolean[] legalActionMask(PlayerView view) {
        return legalActionMask(view, false);
    }

    public static boolean[] legalActionMask(PlayerView view, boolean allowDeepAllIn) {
        LegalActions legal = view.legalActions();
        boolean[] mask = new boolean[ACTION_COUNT];

        mask[0] = legal.canFold() && !legal.canCheck();
        mask[1] = legal.canCheck() || legal.canCall();
        boolean canAggro = legal.canBet() || legal.canRaise();
        mask[2] = canAggro;
        mask[3] = canAggro;
        mask[4] = canAggro;

        if (allowDeepAllIn) {
            mask[5] = legal.canAllIn();
        } else {
            SeatView me = findViewerSeat(view);
            long myStack = me != null ? me.stack() : 0L;
            long pot = Math.max(view.config().bigBlind(), view.totalPot());
            long toCall = legal.canCall() ? legal.callAmount() : 0L;
            boolean shortSpr = myStack <= pot * 3L;
            boolean bigFacingBet = myStack > 0 && toCall >= myStack * 0.35;
            mask[5] = legal.canAllIn() && (!canAggro || shortSpr || bigFacingBet);
        }

        boolean any = false;
        for (boolean b : mask) {
            if (b) {
                any = true;
                break;
            }
        }
        if (!any) mask[1] = true;
        return mask;
    }

    public static PlayerAction toPlayerAction(String playerId, int actionIdx, PlayerView view) {
        LegalActions legal = view.legalActions();
        long pot = Math.max(view.config().bigBlind(), view.totalPot());

        return switch (actionIdx) {
            case 0 -> legal.canFold() ? PlayerAction.fold(playerId) : passiveFallback(playerId, legal);
            case 1 -> passiveFallback(playerId, legal);
            case 2 -> aggroAction(playerId, legal, pot, view.currentBet(), 0.38);
            case 3 -> aggroAction(playerId, legal, pot, view.currentBet(), 0.75);
            case 4 -> aggroAction(playerId, legal, pot, view.currentBet(), 1.25);
            case 5 -> legal.canAllIn() ? PlayerAction.allIn(playerId) : passiveFallback(playerId, legal);
            default -> passiveFallback(playerId, legal);
        };
    }

    public static int mapActionToBucket(PlayerAction action, PlayerView view) {
        if (action.type() == ActionType.FOLD) return 0;
        if (action.type() == ActionType.CHECK || action.type() == ActionType.CALL) return 1;
        if (action.type() == ActionType.ALL_IN) return 5;

        double pot = Math.max(1.0, view.totalPot() + view.currentBet());
        double ratio = action.amount() / pot;
        if (ratio < 0.55) return 2;
        if (ratio < 0.95) return 3;
        return 4;
    }

    private static float estimateQuickEquity(List<Card> hole, List<Card> board, int oppCount, int trials) {
        long usedMask = 0L;
        for (Card c : hole) usedMask |= 1L << c.id();
        for (Card c : board) usedMask |= 1L << c.id();

        Card[] deck = new Card[Card.DECK_SIZE - hole.size() - board.size()];
        int deckLen = 0;
        for (int id = 0; id < Card.DECK_SIZE; id++) {
            if ((usedMask & (1L << id)) == 0L) deck[deckLen++] = Card.fromId(id);
        }

        int boardMissing = 5 - board.size();
        int needed = boardMissing + oppCount * 2;
        if (needed > deckLen) return 0.5f;

        Card[] mySeven = new Card[7];
        Card[] oppSeven = new Card[7];
        mySeven[0] = hole.get(0);
        mySeven[1] = hole.get(1);
        for (int i = 0; i < board.size(); i++) {
            Card bc = board.get(i);
            mySeven[2 + i] = bc;
            oppSeven[2 + i] = bc;
        }

        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double scoreSum = 0.0;

        for (int t = 0; t < trials; t++) {
            for (int i = 0; i < needed; i++) {
                int j = i + rng.nextInt(deckLen - i);
                Card tmp = deck[i];
                deck[i] = deck[j];
                deck[j] = tmp;
            }
            for (int b = 0; b < boardMissing; b++) {
                Card drawn = deck[b];
                mySeven[2 + board.size() + b] = drawn;
                oppSeven[2 + board.size() + b] = drawn;
            }

            int myEval = HandEvaluator.evaluateScore(mySeven, 7);
            int bestOpp = Integer.MIN_VALUE;
            int ties = 0;
            int ptr = boardMissing;
            for (int o = 0; o < oppCount; o++) {
                oppSeven[0] = deck[ptr++];
                oppSeven[1] = deck[ptr++];
                int oppEval = HandEvaluator.evaluateScore(oppSeven, 7);
                if (oppEval > bestOpp) {
                    bestOpp = oppEval;
                    ties = 1;
                } else if (oppEval == bestOpp) {
                    ties++;
                }
            }
            if (myEval > bestOpp) scoreSum += 1.0;
            else if (myEval == bestOpp) scoreSum += 1.0 / (ties + 1);
        }
        return (float) (scoreSum / trials);
    }

    private static PlayerAction aggroAction(String playerId, LegalActions legal, long pot, long currentBet, double potFraction) {
        if (legal.canBet()) {
            long target = clamp(Math.round(pot * potFraction), legal.minBet(), legal.maxBet());
            return PlayerAction.bet(playerId, target);
        }
        if (legal.canRaise()) {
            long desired = Math.round(currentBet + pot * potFraction);
            long target = clamp(desired, legal.minRaise(), legal.maxRaise());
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

    private static SeatView findViewerSeat(PlayerView view) {
        String id = view.viewerPlayerId();
        if (id == null) return null;
        for (SeatView s : view.seats()) {
            if (id.equals(s.playerId())) return s;
        }
        return null;
    }

    private static double evaluatePreflopStrength(Card a, Card b) {
        int hi = Math.max(a.rank().value(), b.rank().value());
        int lo = Math.min(a.rank().value(), b.rank().value());
        boolean suited = a.suit() == b.suit();
        boolean paired = hi == lo;
        int gap = hi - lo;

        double score = switch (hi) {
            case 14 -> 10.0;
            case 13 -> 8.0;
            case 12 -> 7.0;
            case 11 -> 6.0;
            default -> hi / 2.0;
        };

        if (paired) {
            score = Math.max(5.0, score * 2.0);
        } else {
            if (suited) score += 2.0;
            score -= switch (gap) {
                case 1 -> 0.0;
                case 2 -> 1.0;
                case 3 -> 2.0;
                case 4 -> 4.0;
                default -> 5.0;
            };
            if (gap <= 2 && hi < 12) score += 1.0;
        }
        return Math.clamp(score / 14.0, 0.0, 1.0);
    }

    private static boolean hasFlushDraw(List<Card> cards) {
        int[] counts = new int[4];
        for (Card c : cards) counts[c.suit().ordinal()]++;
        for (Suit s : Suit.values()) if (counts[s.ordinal()] == 4) return true;
        return false;
    }

    private static boolean hasStraightDraw(List<Card> cards) {
        int mask = 0;
        for (Card c : cards) mask |= 1 << (c.rank().value() - 2);
        for (int low = 0; low <= 8; low++) if (Integer.bitCount((mask >> low) & 0b11111) == 4) return true;
        int wheelMask = ((mask >> 12) & 1) | ((mask & 0b1111) << 1);
        return Integer.bitCount(wheelMask) == 4;
    }

    private static boolean isBoardPaired(List<Card> board) {
        for (int i = 0; i < board.size(); i++)
            for (int j = i + 1; j < board.size(); j++)
                if (board.get(i).rank() == board.get(j).rank()) return true;
        return false;
    }

    private static boolean isBoardConnected(List<Card> board) {
        if (board.size() < 3) return false;
        int mask = 0;
        for (Card c : board) mask |= 1 << (c.rank().value() - 2);
        for (int low = 0; low <= 8; low++) if (Integer.bitCount((mask >> low) & 0b11111) >= 3) return true;
        return false;
    }

    private static int maxSuitCount(List<Card> board) {
        int[] counts = new int[4];
        int max = 0;
        for (Card c : board) {
            int cnt = ++counts[c.suit().ordinal()];
            if (cnt > max) max = cnt;
        }
        return max;
    }

    private static long clamp(long v, long min, long max) {
        return Math.max(min, Math.min(max, v));
    }
}