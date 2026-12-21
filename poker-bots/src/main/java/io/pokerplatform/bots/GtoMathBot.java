package io.pokerplatform.bots;

import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.card.Suit;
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
 * Усиленный математический бот (GTO-Math v2):
 * - 6-max/HU позиционные диапазоны + изоляция лимперов + Push/Fold;
 * - отслеживание префлоп-инициативы и сбалансированный C-Bet на флопе;
 * - диапазон-фильтрованное Monte Carlo эквити на постфлопе + Pot Odds + MDF.
 */
public final class GtoMathBot implements PokerBot {
    private static final int MC_ROLLOUTS = 240;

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
        return "GTO_MATH";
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

    // -------------------------------------------------------------------------
    // ПРЕФЛОП: Широкие позиционные диапазоны + Изоляция лимперов + 3-бет
    // -------------------------------------------------------------------------

    private PlayerAction decidePreflop(PlayerView view, LegalActions legal) {
        Card c1 = view.myHoleCards().get(0);
        Card c2 = view.myHoleCards().get(1);
        double strength = evaluatePreflopStrength(c1, c2);
        double roll = random.nextDouble();

        double bb = Math.max(1.0, view.config().bigBlind());
        SeatView me = findMySeat(view);
        long myStack = me != null ? me.stack() : 0L;
        long myTotalOnStreet = me != null ? me.streetContribution() : 0L;
        double effStackBB = (myStack + myTotalOnStreet) / bb;

        int activeCount = countInHand(view);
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

        // 1. Короткий стек (Push / Fold <= 13 BB)
        if (effStackBB <= 13.0) {
            double pushThreshold = isLatePos ? 0.42 : (isBlind ? 0.48 : 0.54);
            if (strength >= pushThreshold && legal.canAllIn()) {
                if (view.currentBet() <= bb || strength >= 0.58 || potOdds <= 0.35) {
                    wasPreflopAggressor = true;
                    return PlayerAction.allIn(id);
                }
            }
            if (legal.canCheck()) {
                return PlayerAction.check(id);
            }
            if (legal.canCall() && strength >= 0.50 + potOdds * 0.35) {
                return PlayerAction.call(id);
            }
            return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
        }

        // 2. Нет рейза (открытие или изоляция лимперов!)
        if (view.currentBet() <= bb) {
            int limpers = countPreflopLimpers(view, bb);
            double openThreshold = isHeadsUp
                    ? (isButton ? 0.28 : 0.46)
                    : (isButton ? 0.33 : (isLatePos ? 0.37 : (isMidPos ? 0.43 : (isBlind ? 0.42 : 0.48))));

            if (strength >= openThreshold) {
                // Изолируем лимперов крупнее: 2.5 BB + 1 BB за каждого лимпера
                double sizeBB = (isBlind && !isHeadsUp ? 3.2 : 2.5) + limpers * 1.0;
                if (legal.canRaise()) {
                    wasPreflopAggressor = true;
                    long openSize = Math.round(bb * sizeBB);
                    return PlayerAction.raise(id, clamp(openSize, legal.minRaise(), legal.maxRaise()));
                }
                if (legal.canBet()) {
                    wasPreflopAggressor = true;
                    long openSize = Math.round(bb * sizeBB);
                    return PlayerAction.bet(id, clamp(openSize, legal.minBet(), legal.maxBet()));
                }
            }

            if (legal.canCheck()) {
                return PlayerAction.check(id);
            }
            // Дешёвый комплит с SB при лимпах с играбельной рукой
            if (legal.canCall() && potOdds <= 0.22 && strength >= 0.30) {
                return PlayerAction.call(id);
            }
            return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
        }

        // 3. Перед нами Open-Raise (до ~4.5 BB)
        if (view.currentBet() <= bb * 4.5) {
            boolean value3Bet = strength >= 0.69;
            boolean bluff3Bet = !value3Bet && strength >= 0.48 && strength <= 0.56 && (c1.suit() == c2.suit()) && roll < 0.24;

            if ((value3Bet || bluff3Bet) && legal.canRaise()) {
                wasPreflopAggressor = true;
                long target = Math.round(view.currentBet() * (isLatePos ? 3.0 : 3.4));
                return PlayerAction.raise(id, clamp(target, legal.minRaise(), legal.maxRaise()));
            }

            double callThreshold = (isLatePos || (me != null && me.isBigBlind()))
                    ? 0.40 + potOdds * 0.42
                    : 0.49 + potOdds * 0.45;

            if (legal.canCall() && strength >= callThreshold) {
                return PlayerAction.call(id);
            }
            return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
        }

        // 4. Перед нами 3-бет / 4-бет (> 4.5 BB)
        if (strength >= 0.82) {
            if (legal.canRaise() && roll < 0.78) {
                wasPreflopAggressor = true;
                long target = Math.round(view.currentBet() * 2.4);
                if (target >= myStack * 0.55 && legal.canAllIn()) {
                    return PlayerAction.allIn(id);
                }
                return PlayerAction.raise(id, clamp(target, legal.minRaise(), legal.maxRaise()));
            }
            if (legal.canAllIn() && strength >= 0.89) {
                wasPreflopAggressor = true;
                return PlayerAction.allIn(id);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        double call3BetThreshold = 0.64 + potOdds * 0.35;
        if (legal.canCall() && strength >= call3BetThreshold) {
            return PlayerAction.call(id);
        }
        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    // -------------------------------------------------------------------------
    // ПОСТФЛОП: Инициатива (C-Bet) + Диапазон-фильтрованное эквити + MDF
    // -------------------------------------------------------------------------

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
        boolean hasDraw = !onRiver && (hasFlushDraw(combined) || hasStraightDraw(combined));

        int oppCount = Math.max(1, countInHand(view) - 1);
        double bb = Math.max(1.0, view.config().bigBlind());
        boolean multiway = oppCount >= 2;
        boolean facingBet = legal.canCall();
        boolean seriousPot = view.totalPot() >= bb * 8.0 || facingBet;

        double equity = estimateMonteCarloEquity(hole, board, oppCount, seriousPot, facingBet, MC_ROLLOUTS);

        SeatView me = findMySeat(view);
        long myStack = me != null ? me.stack() : 0L;
        long pot = Math.max(view.config().bigBlind(), view.totalPot());
        double spr = (double) myStack / pot;
        double roll = random.nextDouble();

        // Вариант А: Можно чекнуть
        if (legal.canCheck()) {
            // Монстры (две пары+ в мультипоте или 75%+ эквити)
            boolean monster = equity >= 0.76
                    || (cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() && equity >= 0.62)
                    || (!multiway && cat.ordinal() >= HandCategory.TWO_PAIR.ordinal() && equity >= 0.64);

            if (monster) {
                if (roll < 0.88 && legal.canBet()) {
                    double frac = onRiver ? 0.78 : 0.66;
                    long target = Math.round(Math.max(pot * frac, legal.minBet()));
                    if (spr <= 1.25 && legal.canAllIn()) {
                        return PlayerAction.allIn(id);
                    }
                    return PlayerAction.bet(id, clamp(target, legal.minBet(), legal.maxBet()));
                }
                return PlayerAction.check(id);
            }

            // Среднее вэлью (одной паре в мультипоте требуется более высокое эквити)
            double valueThreshold = multiway ? 0.60 : 0.54;
            if (equity >= valueThreshold && (!multiway || cat.ordinal() >= HandCategory.TWO_PAIR.ordinal() || equity >= 0.64)) {
                if (roll < 0.68 && legal.canBet()) {
                    long target = Math.round(Math.max(pot * 0.48, legal.minBet()));
                    return PlayerAction.bet(id, clamp(target, legal.minBet(), legal.maxBet()));
                }
                return PlayerAction.check(id);
            }

            // Продолженная ставка (C-Bet) на флопе как префлоп-агрессор (не сдаём банк бесплатно!)
            if (onFlop && wasPreflopAggressor && oppCount <= 2 && legal.canBet()) {
                double cbetFreq = hasDraw ? 0.72 : (equity >= 0.34 ? 0.55 : 0.35);
                if (roll < cbetFreq) {
                    long target = Math.round(Math.max(pot * 0.38, legal.minBet()));
                    return PlayerAction.bet(id, clamp(target, legal.minBet(), legal.maxBet()));
                }
            }

            // Полублеф с сильным дро на флопе / тёрне
            if (!onRiver && hasDraw && equity >= 0.30 && roll < 0.55 && legal.canBet()) {
                long target = Math.round(Math.max(pot * 0.55, legal.minBet()));
                return PlayerAction.bet(id, clamp(target, legal.minBet(), legal.maxBet()));
            }

            // Редкий поляризованный блеф на ривере
            if (onRiver && !multiway && equity < 0.24 && roll < 0.14 && legal.canBet()) {
                long target = Math.round(Math.max(pot * 0.70, legal.minBet()));
                return PlayerAction.bet(id, clamp(target, legal.minBet(), legal.maxBet()));
            }

            return PlayerAction.check(id);
        }

        // Вариант Б: Перед нами ставка
        double toCall = legal.callAmount();
        double potOdds = toCall / Math.max(1.0, pot + toCall);
        double mdf = pot / Math.max(1.0, pot + toCall);

        // Вэлью-рейз с очень сильной рукой
        if (equity >= 0.80 || (cat.ordinal() >= HandCategory.THREE_OF_A_KIND.ordinal() && equity >= 0.70)) {
            if (legal.canRaise() && roll < 0.75) {
                long desired = Math.round(view.currentBet() + pot * 0.85);
                if (spr <= 1.6 && legal.canAllIn()) {
                    return PlayerAction.allIn(id);
                }
                return PlayerAction.raise(id, clamp(desired, legal.minRaise(), legal.maxRaise()));
            }
            if (legal.canAllIn() && spr <= 1.2) {
                return PlayerAction.allIn(id);
            }
            return legal.canCall() ? PlayerAction.call(id) : safePassive(legal);
        }

        // Полублеф-рейз с сильным дро на флопе/тёрне
        if (!onRiver && hasDraw && equity >= 0.42 && legal.canRaise() && roll < 0.26) {
            long desired = Math.round(view.currentBet() + pot * 0.75);
            return PlayerAction.raise(id, clamp(desired, legal.minRaise(), legal.maxRaise()));
        }

        // Защита коллом с учётом улицы, Pot Odds и MDF
        double margin = onRiver ? 0.05 : (hasDraw ? -0.04 : 0.02);
        if (multiway && cat.ordinal() <= HandCategory.ONE_PAIR.ordinal()) {
            margin += 0.05; // в мультипоте одна пара чаще бита
        }
        double requiredEquity = potOdds + margin;

        if (toCall <= pot * 0.25) {
            requiredEquity = Math.min(requiredEquity, potOdds * 0.90);
        }
        if (toCall > pot * 1.1) {
            requiredEquity = Math.max(requiredEquity, Math.min(0.64, 1.0 - mdf * 0.85));
        }

        if (legal.canCall() && equity >= requiredEquity) {
            return PlayerAction.call(id);
        }

        return legal.canFold() ? PlayerAction.fold(id) : safePassive(legal);
    }

    // -------------------------------------------------------------------------
    // ДИАПАЗОН-ФИЛЬТРОВАННОЕ MONTE CARLO ЭКВИТИ
    // -------------------------------------------------------------------------

    private double estimateMonteCarloEquity(
            List<Card> hole,
            List<Card> board,
            int oppCount,
            boolean seriousPot,
            boolean facingBet,
            int trials
    ) {
        long usedMask = 0L;
        for (Card c : hole) usedMask |= 1L << c.id();
        for (Card c : board) usedMask |= 1L << c.id();

        Card[] deck = new Card[Card.DECK_SIZE - hole.size() - board.size()];
        int deckLen = 0;
        for (int id = 0; id < Card.DECK_SIZE; id++) {
            if ((usedMask & (1L << id)) == 0L) {
                deck[deckLen++] = Card.fromId(id);
            }
        }

        int boardMissing = 5 - board.size();
        int neededCards = boardMissing + oppCount * 2;
        if (neededCards > deckLen) {
            return 0.5;
        }

        int currentCount = 2 + board.size();
        Card[] mySeven = new Card[7];
        Card[] oppSeven = new Card[7];
        Card[] oppCurrent = new Card[currentCount];

        mySeven[0] = hole.get(0);
        mySeven[1] = hole.get(1);
        for (int i = 0; i < board.size(); i++) {
            Card bc = board.get(i);
            mySeven[2 + i] = bc;
            oppSeven[2 + i] = bc;
            oppCurrent[2 + i] = bc;
        }

        boolean filterPostflopAir = board.size() >= 4 && seriousPot;
        double airRejectProb = (board.size() == 5 && facingBet) ? 0.78 : 0.65;

        double scoreSum = 0.0;

        for (int t = 0; t < trials; t++) {
            // 1. Выбираем недостающие карты борда в [0 .. boardMissing - 1]
            for (int i = 0; i < boardMissing; i++) {
                int j = i + random.nextInt(deckLen - i);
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
            int tieCount = 0;

            // 2. Выбираем руки оппонентов с отсевом мусора, без единого дубликата
            int ptr = boardMissing;
            for (int o = 0; o < oppCount; o++) {
                for (int attempt = 0; attempt < 3; attempt++) {
                    int i1 = ptr + random.nextInt(deckLen - ptr);
                    Card tmp1 = deck[ptr];
                    deck[ptr] = deck[i1];
                    deck[i1] = tmp1;

                    int i2 = (ptr + 1) + random.nextInt(deckLen - (ptr + 1));
                    Card tmp2 = deck[ptr + 1];
                    deck[ptr + 1] = deck[i2];
                    deck[i2] = tmp2;

                    if (attempt == 2) break;

                    Card cA = deck[ptr];
                    Card cB = deck[ptr + 1];
                    if (seriousPot && evaluatePreflopStrength(cA, cB) < 0.25 && random.nextDouble() < 0.65) {
                        continue;
                    }
                    if (filterPostflopAir) {
                        oppCurrent[0] = cA;
                        oppCurrent[1] = cB;
                        int oppCat = HandEvaluator.evaluateScore(oppCurrent, currentCount) >>> 20;
                        if (oppCat == 0 && random.nextDouble() < airRejectProb) {
                            continue;
                        }
                    }
                    break;
                }

                oppSeven[0] = deck[ptr++];
                oppSeven[1] = deck[ptr++];
                int oppEval = HandEvaluator.evaluateScore(oppSeven, 7);
                if (oppEval > bestOpp) {
                    bestOpp = oppEval;
                    tieCount = 1;
                } else if (oppEval == bestOpp) {
                    tieCount++;
                }
            }

            if (myEval > bestOpp) {
                scoreSum += 1.0;
            } else if (myEval == bestOpp) {
                scoreSum += 1.0 / (tieCount + 1);
            }
        }

        return scoreSum / trials;
    }

    // -------------------------------------------------------------------------
    // ВСПОМОГАТЕЛЬНЫЕ ФУНКЦИИ
    // -------------------------------------------------------------------------

    private PlayerAction safePassive(LegalActions legal) {
        if (legal.canCheck()) return PlayerAction.check(id);
        if (legal.canCall()) return PlayerAction.call(id);
        if (legal.canFold()) return PlayerAction.fold(id);
        return PlayerAction.allIn(id);
    }

    private SeatView findMySeat(PlayerView view) {
        for (SeatView s : view.seats()) {
            if (id.equals(s.playerId())) return s;
        }
        return null;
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

    private static int countInHand(PlayerView view) {
        int c = 0;
        for (SeatView s : view.seats()) {
            if (s.status() == PlayerStatus.ACTIVE || s.status() == PlayerStatus.ALL_IN) {
                c++;
            }
        }
        return c;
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

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}