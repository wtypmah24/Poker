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
import java.util.List;

/**
 * Кодирует публичный и собственный PlayerView в 36 числовых признаков для нейросети
 * и преобразует 6 абстрактных действий обратно в легальные PlayerAction.
 */
public final class FeatureExtractor {
    public static final int FEATURE_DIM = 36;
    public static final int ACTION_COUNT = 6;

    public static final String[] ACTION_LABELS = {
            "Fold", "Check/Call", "Bet/Raise S", "Bet/Raise M", "Bet/Raise L", "All-In"
    };

    private FeatureExtractor() {
    }

    public static float[] extract(PlayerView view) {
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

        // 3. Сила текущей комбинации и дро (11)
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
                if (cur != null) {
                    cat = cur.category();
                }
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
        if (!board.isEmpty() && hole.size() >= 2) {
            int maxBoardRank = 0;
            for (Card b : board) {
                maxBoardRank = Math.max(maxBoardRank, b.rank().value());
                for (Card h : hole) {
                    if (h.rank().value() == b.rank().value()) {
                        matchesBoard = true;
                        if (h.rank().value() == maxBoardRank) {
                            topPairOrOverpair = true;
                        }
                    }
                }
            }
            if (paired && hi > maxBoardRank) {
                topPairOrOverpair = true;
            }
        }
        f[idx++] = matchesBoard ? 1f : 0f;
        f[idx++] = topPairOrOverpair ? 1f : 0f;

        // 4. Текстура борда (3)
        f[idx++] = board.size() / 5f;
        f[idx++] = isBoardPaired(board) ? 1f : 0f;
        f[idx++] = maxSuitCount(board) / 5f;

        // 5. Математика банка и ставок (8)
        double bb = Math.max(1.0, view.config().bigBlind());
        SeatView me = findViewerSeat(view);
        long myStack = me != null ? me.stack() : 0L;
        long myStreetContrib = me != null ? me.streetContribution() : 0L;
        LegalActions legal = view.legalActions();
        long toCall = legal.canCall() ? legal.callAmount() : 0L;
        double pot = Math.max(1.0, view.totalPot());

        f[idx++] = (float) Math.min(200.0, myStack / bb) / 200f;
        f[idx++] = (float) Math.min(200.0, pot / bb) / 200f;
        f[idx++] = (float) Math.min(100.0, toCall / bb) / 100f;
        f[idx++] = toCall > 0 ? (float) (toCall / (pot + toCall)) : 0f;
        f[idx++] = (float) Math.min(20.0, myStack / Math.max(bb, pot)) / 20f;
        f[idx++] = (float) Math.min(100.0, myStreetContrib / bb) / 100f;
        f[idx++] = legal.canCall() ? 1f : 0f;
        f[idx++] = (legal.canBet() || legal.canRaise()) ? 1f : 0f;

        // 6. Позиция и стол (3)
        int maxSeats = Math.max(2, view.config().maxSeats());
        int inHand = 0;
        int active = 0;
        for (SeatView s : view.seats()) {
            if (s.status() == PlayerStatus.ACTIVE) {
                active++;
                inHand++;
            } else if (s.status() == PlayerStatus.ALL_IN) {
                inHand++;
            }
        }
        int mySeatIdx = me != null ? me.seatIndex() : 0;
        int distFromBtn = Math.floorMod(mySeatIdx - Math.max(0, view.buttonSeat()), maxSeats);
        f[idx++] = inHand / (float) maxSeats;
        f[idx++] = active / (float) maxSeats;
        f[idx++] = distFromBtn / (float) Math.max(1, maxSeats - 1);

        return f;
    }

    public static boolean[] legalActionMask(PlayerView view) {
        LegalActions legal = view.legalActions();
        boolean[] mask = new boolean[ACTION_COUNT];

        // Запрещаем бессмысленный fold, когда можно бесплатно прочекать
        mask[0] = legal.canFold() && !legal.canCheck();
        mask[1] = legal.canCheck() || legal.canCall();
        boolean canAggro = legal.canBet() || legal.canRaise();
        mask[2] = canAggro;
        mask[3] = canAggro;
        mask[4] = canAggro;

        // Запрещаем бессмысленные open-пуши на 100 BB: All-In доступен при SPR <= 3, крупном колле или отсутствии обычного рейза
        SeatView me = findViewerSeat(view);
        long myStack = me != null ? me.stack() : 0L;
        long pot = Math.max(view.config().bigBlind(), view.totalPot());
        long toCall = legal.canCall() ? legal.callAmount() : 0L;
        boolean shortSpr = myStack <= pot * 3L;
        boolean bigFacingBet = myStack > 0 && toCall >= myStack * 0.35;
        mask[5] = legal.canAllIn() && (!canAggro || shortSpr || bigFacingBet);

        boolean any = false;
        for (boolean b : mask) {
            if (b) {
                any = true;
                break;
            }
        }
        if (!any) {
            mask[1] = true;
        }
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
        return Math.max(0.0, Math.min(1.0, score / 14.0));
    }

    private static boolean hasFlushDraw(List<Card> cards) {
        int[] counts = new int[4];
        for (Card c : cards) counts[c.suit().ordinal()]++;
        for (Suit s : Suit.values()) {
            if (counts[s.ordinal()] == 4) return true;
        }
        return false;
    }

    private static boolean hasStraightDraw(List<Card> cards) {
        int mask = 0;
        for (Card c : cards) mask |= 1 << (c.rank().value() - 2);
        for (int low = 0; low <= 8; low++) {
            if (Integer.bitCount((mask >> low) & 0b11111) == 4) return true;
        }
        int wheelMask = ((mask >> 12) & 1) | ((mask & 0b1111) << 1);
        return Integer.bitCount(wheelMask) == 4;
    }

    private static boolean isBoardPaired(List<Card> board) {
        for (int i = 0; i < board.size(); i++) {
            for (int j = i + 1; j < board.size(); j++) {
                if (board.get(i).rank() == board.get(j).rank()) return true;
            }
        }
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