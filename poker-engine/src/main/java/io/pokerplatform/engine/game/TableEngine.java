package io.pokerplatform.engine.game;

import io.pokerplatform.engine.card.Card;
import java.util.stream.Collectors;
import java.util.Collections;
import java.util.Arrays;
import io.pokerplatform.engine.card.Deck;
import io.pokerplatform.engine.eval.HandEvaluator;
import io.pokerplatform.engine.eval.HandRank;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.view.HandReplay;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.SeatView;
import io.pokerplatform.engine.view.ShowdownHand;
import io.pokerplatform.engine.view.TableSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/**
 * Authoritative, deterministic, pure-Java No-Limit Texas Hold'em table state machine.
 * <p>
 * This class has zero dependencies on Spring, HTTP, WebSockets, databases, or threads.
 * It does not distinguish between human players and AI bots, and can be driven at high speed
 * for headless AI simulations or wrapped by a server for real-time multiplayer games.
 */
public final class TableEngine {
    private TableConfig config;
    private TableConfig pendingBlinds;
    private final SeatState[] seats;
    private final Deck deck = new Deck();

    private GamePhase phase = GamePhase.WAITING;
    private long handNumber = 0;
    private long lastHandSeed = 0;
    private long sequenceNumber = 0;

    private int buttonSeat = -1;
    private int smallBlindSeat = -1;
    private int bigBlindSeat = -1;
    private int activeSeat = -1;

    private long currentBet = 0;
    private long lastFullRaiseSize = 0;

    private final Set<Integer> actedThisRound = new HashSet<>();
    private final Set<Integer> actedSinceLastFullRaise = new HashSet<>();
    private final List<Card> communityCards = new ArrayList<>(5);
    private final List<ShowdownHand> showdownHands = new ArrayList<>();
    private final List<String> lastWinnerIds = new ArrayList<>();
    private final Map<String, Long> removedHandContributions = new HashMap<>();

    private final List<GameEvent> pendingEvents = new ArrayList<>();

    // Hand replay tracking
    private boolean recordingHand = false;
    private int replayPrevButtonSeat = -1;
    private List<HandReplay.InitialSeat> replayInitialSeats = Collections.emptyList();
    private final List<PlayerAction> replayActions = new ArrayList<>();
    private final List<GameEvent> replayEvents = new ArrayList<>();
    private HandReplay lastHandReplay;

    public TableEngine(TableConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.seats = new SeatState[config.maxSeats()];
        this.lastFullRaiseSize = config.bigBlind();
    }

    // -------------------------------------------------------------------------
    // Configuration & Seating
    // -------------------------------------------------------------------------

    public TableConfig config() {
        return config;
    }

    public GamePhase phase() {
        return phase;
    }

    public long handNumber() {
        return handNumber;
    }

    public int buttonSeat() {
        return buttonSeat;
    }

    public int activeSeat() {
        return activeSeat;
    }

    public String activePlayerId() {
        return (activeSeat >= 0 && seats[activeSeat] != null) ? seats[activeSeat].playerId : null;
    }

    /**
     * Schedules new blind levels. Applied immediately if no hand is in progress,
     * otherwise cleanly at the start of the next hand.
     */
    public void updateBlinds(long smallBlind, long bigBlind, long ante) {
        TableConfig next = config.withBlinds(smallBlind, bigBlind, ante);
        if (phase.isHandInProgress()) {
            this.pendingBlinds = next;
        } else {
            this.config = next;
            this.pendingBlinds = null;
            emit(new GameEvent.BlindsChanged(nextSeq(), handNumber, smallBlind, bigBlind, ante));
        }
    }

    public void seatPlayer(int seatIndex, String playerId, String displayName, long buyIn, boolean isBot) {
        validateSeatIndex(seatIndex);
        if (playerId == null || playerId.trim().isEmpty()) {
            throw new GameException("INVALID_PLAYER", "playerId must not be blank");
        }
        if (buyIn <= 0) {
            throw new GameException("INVALID_BUY_IN", "Buy-in must be positive");
        }
        if (seats[seatIndex] != null) {
            throw new GameException("SEAT_OCCUPIED", "Seat " + seatIndex + " is already occupied");
        }
        if (findSeatByPlayerId(playerId) != null) {
            throw new GameException("ALREADY_SEATED", "Player is already seated at this table");
        }
        String safeName = (displayName == null || displayName.trim().isEmpty()) ? playerId : displayName;
        SeatState seat = new SeatState(seatIndex, playerId, safeName, isBot, buyIn);
        if (phase.isHandInProgress()) {
            seat.status = PlayerStatus.SITTING_OUT;
            seat.sitOutNextHand = false;
        }
        seats[seatIndex] = seat;
        emit(new GameEvent.PlayerSeated(nextSeq(), handNumber, seatIndex, playerId, safeName, buyIn, isBot));
    }

    public int seatPlayerAuto(String playerId, String displayName, long buyIn, boolean isBot) {
        for (int i = 0; i < seats.length; i++) {
            if (seats[i] == null) {
                seatPlayer(i, playerId, displayName, buyIn, isBot);
                return i;
            }
        }
        throw new GameException("TABLE_FULL", "Table has no empty seats");
    }

    /**
     * Removes a player from the table and returns their remaining stack.
     * If the player is currently active in a hand, their hand is automatically folded first.
     */
    public long removePlayer(String playerId) {
        SeatState seat = requireSeat(playerId);
        long returnedStack = seat.stack;
        int seatIdx = seat.seatIndex;
        boolean wasActiveTurn = (phase.isBettingPhase() && activeSeat == seatIdx);
        boolean wasInHand = (phase.isHandInProgress() && seat.status.isInHand());

        if (wasInHand) {
            seat.status = PlayerStatus.FOLDED;
            seat.lastAction = "FOLD";
            seat.lastActionAmount = 0;
            if (wasActiveTurn) {
                emit(new GameEvent.PlayerActed(nextSeq(), handNumber, phase, playerId, ActionType.FOLD, 0, seat.streetContribution, seat.stack, false, false));
                replayActions.add(PlayerAction.fold(playerId));
            }
        }

        if (wasInHand && seat.totalContribution > 0) {
            removedHandContributions.merge(playerId, seat.totalContribution, Long::sum);
        }

        seats[seatIdx] = null;
        emit(new GameEvent.PlayerLeft(nextSeq(), handNumber, seatIdx, playerId, returnedStack));

        if (wasInHand && phase.isBettingPhase()) {
            advanceAfterAction(wasActiveTurn);
        } else if (phase == GamePhase.WAITING || phase == GamePhase.HAND_COMPLETE) {
            if (countEligibleForNextHand() < 2) {
                phase = GamePhase.WAITING;
                activeSeat = -1;
            }
        }
        return returnedStack;
    }

    public void rebuy(String playerId, long amount) {
        if (!config.allowRebuy()) {
            throw new GameException("REBUY_DISABLED", "Rebuys are disabled at this table");
        }
        if (amount <= 0) {
            throw new GameException("INVALID_AMOUNT", "Rebuy amount must be positive");
        }
        SeatState seat = requireSeat(playerId);
        if (phase.isHandInProgress() && seat.status.isInHand()) {
            throw new GameException("REBUY_IN_HAND", "Cannot rebuy while active in a hand");
        }
        seat.stack += amount;
        if (seat.status == PlayerStatus.ELIMINATED && !seat.sitOutNextHand) {
            seat.status = PlayerStatus.ACTIVE;
        }
        emit(new GameEvent.PlayerRebought(nextSeq(), handNumber, playerId, amount, seat.stack));
    }

    public void setSitOut(String playerId, boolean sitOut) {
        SeatState seat = requireSeat(playerId);
        seat.sitOutNextHand = sitOut;
        if (!phase.isHandInProgress()) {
            if (sitOut) {
                seat.status = PlayerStatus.SITTING_OUT;
            } else if (seat.stack > 0) {
                seat.status = PlayerStatus.ACTIVE;
            }
        }
    }

    public void setButtonSeatForReplay(int previousButtonSeat) {
        this.buttonSeat = previousButtonSeat;
    }

    public int occupiedCount() {
        int count = 0;
        for (SeatState seat : seats) {
            if (seat != null) {
                count++;
            }
        }
        return count;
    }

    public int countPlayersWithChips() {
        int count = 0;
        for (SeatState seat : seats) {
            if (seat != null && seat.stack > 0) {
                count++;
            }
        }
        return count;
    }

    public int countEligibleForNextHand() {
        int count = 0;
        for (SeatState seat : seats) {
            if (seat != null && seat.stack > 0 && !seat.sitOutNextHand && seat.status != PlayerStatus.ELIMINATED) {
                count++;
            }
        }
        return count;
    }

    public boolean canStartHand() {
        return !phase.isHandInProgress() && countEligibleForNextHand() >= 2;
    }

    // -------------------------------------------------------------------------
    // Hand Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Starts a new deterministic hand using the supplied random seed.
     */
    public void startHand(long seed) {
        if (phase.isHandInProgress()) {
            throw new GameException("HAND_IN_PROGRESS", "A hand is already in progress");
        }

        if (pendingBlinds != null) {
            this.config = pendingBlinds;
            this.pendingBlinds = null;
            emit(new GameEvent.BlindsChanged(nextSeq(), handNumber, config.smallBlind(), config.bigBlind(), config.ante()));
        }

        for (SeatState seat : seats) {
            if (seat != null) {
                if (!seat.sitOutNextHand && seat.stack > 0 && seat.status == PlayerStatus.SITTING_OUT) {
                    seat.status = PlayerStatus.ACTIVE;
                }
                seat.resetForNewHand();
            }
        }

        List<SeatState> eligible = new ArrayList<>();
        for (SeatState seat : seats) {
            if (seat != null && seat.status == PlayerStatus.ACTIVE) {
                eligible.add(seat);
            }
        }
        if (eligible.size() < 2) {
            phase = GamePhase.WAITING;
            throw new GameException("NOT_ENOUGH_PLAYERS", "At least 2 eligible players are required to start a hand");
        }

        // Snapshot state for deterministic replay before advancing button
        replayPrevButtonSeat = this.buttonSeat;
        replayInitialSeats = eligible.stream()
                .map(s -> new HandReplay.InitialSeat(s.seatIndex, s.playerId, s.displayName, s.isBot, s.stack))
                .collect(Collectors.toList());
        replayActions.clear();
        replayEvents.clear();

        handNumber++;
        lastHandSeed = seed;
        communityCards.clear();
        showdownHands.clear();
        lastWinnerIds.clear();
        actedThisRound.clear();
        actedSinceLastFullRaise.clear();
        removedHandContributions.clear();
        currentBet = 0;
        lastFullRaiseSize = config.bigBlind();

        // Advance dealer button and assign blinds
        buttonSeat = findNextEligibleSeatAfter(buttonSeat);
        if (eligible.size() == 2) {
            // Heads-up: Button IS Small Blind
            smallBlindSeat = buttonSeat;
            bigBlindSeat = findNextEligibleSeatAfter(smallBlindSeat);
        } else {
            smallBlindSeat = findNextEligibleSeatAfter(buttonSeat);
            bigBlindSeat = findNextEligibleSeatAfter(smallBlindSeat);
        }

        List<String> participantIds = eligible.stream().map(s -> s.playerId).collect(Collectors.toList());
        recordingHand = true;
        emit(new GameEvent.HandStarted(
                nextSeq(), handNumber, seed,
                buttonSeat, smallBlindSeat, bigBlindSeat,
                config.smallBlind(), config.bigBlind(), config.ante(),
                participantIds
        ));

        // Post optional antes as dead money (not counted toward streetContribution)
        if (config.ante() > 0) {
            for (SeatState seat : eligible) {
                long antePaid = Math.min(config.ante(), seat.stack);
                seat.stack -= antePaid;
                seat.totalContribution += antePaid;
                if (seat.stack == 0) {
                    seat.status = PlayerStatus.ALL_IN;
                }
                emit(new GameEvent.BlindPosted(nextSeq(), handNumber, seat.playerId, "ANTE", antePaid, seat.stack == 0));
            }
        }

        // Post Small Blind and Big Blind
        postBlind(seats[smallBlindSeat], config.smallBlind(), "SB");
        postBlind(seats[bigBlindSeat], config.bigBlind(), "BB");
        currentBet = config.bigBlind();

        // Shuffle and deal 2 hole cards to each participant clockwise starting after button
        deck.resetAndShuffle(new Random(seed));
        for (int round = 0; round < 2; round++) {
            int seatIdx = buttonSeat;
            for (int i = 0; i < eligible.size(); i++) {
                seatIdx = findNextInHandSeatAfter(seatIdx);
                seats[seatIdx].holeCards.add(deck.deal());
            }
        }
        for (SeatState seat : eligible) {
            emit(new GameEvent.HoleCardsDealt(nextSeq(), handNumber, seat.playerId, new ArrayList<>(seat.holeCards)));
        }

        phase = GamePhase.PRE_FLOP;

        // First to act pre-flop: SB/Button in heads-up, UTG (after BB) in 3+ players
        int firstCandidate = (eligible.size() == 2) ? smallBlindSeat : findNextInHandSeatAfter(bigBlindSeat);
        activeSeat = findActiveAtOrAfter(firstCandidate);

        // Handle edge case where players went all-in posting blinds
        if (shouldAutoAdvanceAllInRound()) {
            runoutRemainingStreetsAndShowdown();
        }
    }

    private void postBlind(SeatState seat, long blindAmount, String blindType) {
        if (seat.status != PlayerStatus.ACTIVE && seat.status != PlayerStatus.ALL_IN) {
            return;
        }
        long paid = seat.commit(blindAmount);
        seat.lastAction = blindType;
        seat.lastActionAmount = paid;
        emit(new GameEvent.BlindPosted(nextSeq(), handNumber, seat.playerId, blindType, paid, seat.stack == 0));
    }

    // -------------------------------------------------------------------------
    // Action Validation & Execution
    // -------------------------------------------------------------------------

    public LegalActions getLegalActions(String playerId) {
        if (playerId == null || !phase.isBettingPhase() || activeSeat < 0) {
            return LegalActions.none();
        }
        SeatState seat = seats[activeSeat];
        if (seat == null || !seat.playerId.equals(playerId) || seat.status != PlayerStatus.ACTIVE) {
            return LegalActions.none();
        }
        return computeLegalActions(seat);
    }

    private LegalActions computeLegalActions(SeatState seat) {
        long toCall = Math.max(0, currentBet - seat.streetContribution);
        long maxTotal = seat.streetContribution + seat.stack;
        boolean canReopen = !actedSinceLastFullRaise.contains(seat.seatIndex);

        boolean canFold = toCall > 0;
        boolean canCheck = toCall == 0;
        boolean canCall = toCall > 0 && seat.stack > 0;
        long callAmount = Math.min(toCall, seat.stack);
        long callToTotal = seat.streetContribution + callAmount;

        boolean canBet = false;
        long minBet = 0;
        long maxBet = 0;
        boolean canRaise = false;
        long minRaise = 0;
        long maxRaise = 0;
        boolean isFullRaiseAllowed = false;

        if (currentBet == 0) {
            if (seat.stack > 0) {
                canBet = true;
                minBet = Math.min(config.bigBlind(), maxTotal);
                maxBet = maxTotal;
                isFullRaiseAllowed = maxTotal >= config.bigBlind();
            }
        } else {
            long minRaiseTotal = currentBet + lastFullRaiseSize;
            if (canReopen && maxTotal >= minRaiseTotal) {
                canRaise = true;
                minRaise = minRaiseTotal;
                maxRaise = maxTotal;
                isFullRaiseAllowed = true;
            }
        }

        boolean canAllIn = seat.stack > 0;
        return new LegalActions(
                canFold,
                canCheck,
                canCall,
                callAmount,
                callToTotal,
                canBet,
                minBet,
                maxBet,
                canRaise,
                minRaise,
                maxRaise,
                canAllIn,
                maxTotal,
                isFullRaiseAllowed
        );
    }

    /**
     * Authoritatively validates and applies a player action, advancing the state machine as needed.
     */
    public void applyAction(PlayerAction action) {
        Objects.requireNonNull(action, "action must not be null");
        if (!phase.isBettingPhase()) {
            throw new GameException("NO_BETTING_PHASE", "Cannot apply action during phase: " + phase);
        }
        SeatState seat = (activeSeat >= 0) ? seats[activeSeat] : null;
        if (seat == null || !seat.playerId.equals(action.playerId())) {
            throw new GameException("NOT_YOUR_TURN", "It is not " + action.playerId() + "'s turn to act");
        }
        if (seat.status != PlayerStatus.ACTIVE) {
            throw new GameException("PLAYER_NOT_ACTIVE", "Player is not active in the current hand");
        }

        LegalActions legal = computeLegalActions(seat);
        long added = 0;
        boolean isFullRaise = false;
        ActionType resolvedType = action.type();

        switch (action.type()) {
            case FOLD -> {
                if (!legal.canFold() && !legal.canCheck()) {
                    throw new GameException("ILLEGAL_FOLD", "Cannot fold right now");
                }
                seat.status = PlayerStatus.FOLDED;
                seat.lastAction = "FOLD";
                seat.lastActionAmount = 0;
            }
            case CHECK -> {
                if (!legal.canCheck()) {
                    throw new GameException("ILLEGAL_CHECK", "Cannot check when facing a bet of " + legal.callAmount());
                }
                seat.lastAction = "CHECK";
                seat.lastActionAmount = 0;
            }
            case CALL -> {
                if (!legal.canCall()) {
                    throw new GameException("ILLEGAL_CALL", "There is no bet to call");
                }
                added = seat.commit(legal.callAmount());
                if (seat.stack == 0) {
                    seat.lastAction = "ALL_IN";
                } else {
                    seat.lastAction = "CALL";
                }
                seat.lastActionAmount = added;
            }
            case BET -> {
                if (!legal.canBet()) {
                    throw new GameException("ILLEGAL_BET", "Cannot bet when facing an existing bet; use RAISE");
                }
                long target = action.amount();
                if (target < legal.minBet() || target > legal.maxBet()) {
                    throw new GameException("INVALID_BET_AMOUNT",
                            "Bet must be between " + legal.minBet() + " and " + legal.maxBet() + ", got " + target);
                }
                added = seat.commit(target - seat.streetContribution);
                currentBet = seat.streetContribution;
                isFullRaise = currentBet >= config.bigBlind();
                if (isFullRaise) {
                    lastFullRaiseSize = currentBet;
                    actedSinceLastFullRaise.clear();
                }
                seat.lastAction = (seat.stack == 0) ? "ALL_IN" : "BET";
                seat.lastActionAmount = seat.streetContribution;
            }
            case RAISE -> {
                if (!legal.canRaise()) {
                    throw new GameException("ILLEGAL_RAISE", "Raising is not currently legal for this player");
                }
                long target = action.amount();
                if (target < legal.minRaise() || target > legal.maxRaise()) {
                    throw new GameException("INVALID_RAISE_AMOUNT",
                            "Raise must be between " + legal.minRaise() + " and " + legal.maxRaise() + ", got " + target);
                }
                long raiseIncrement = target - currentBet;
                added = seat.commit(target - seat.streetContribution);
                currentBet = seat.streetContribution;
                isFullRaise = raiseIncrement >= lastFullRaiseSize;
                if (isFullRaise) {
                    lastFullRaiseSize = raiseIncrement;
                    actedSinceLastFullRaise.clear();
                }
                seat.lastAction = (seat.stack == 0) ? "ALL_IN" : "RAISE";
                seat.lastActionAmount = seat.streetContribution;
            }
            case ALL_IN -> {
                if (!legal.canAllIn()) {
                    throw new GameException("ILLEGAL_ALL_IN", "Player has no chips to move all-in");
                }
                added = seat.commit(seat.stack);
                long newTotal = seat.streetContribution;
                if (newTotal > currentBet) {
                    long increment = newTotal - currentBet;
                    if (currentBet == 0) {
                        isFullRaise = newTotal >= config.bigBlind();
                        if (isFullRaise) {
                            lastFullRaiseSize = newTotal;
                            actedSinceLastFullRaise.clear();
                        }
                    } else {
                        isFullRaise = increment >= lastFullRaiseSize;
                        if (isFullRaise) {
                            lastFullRaiseSize = increment;
                            actedSinceLastFullRaise.clear();
                        }
                    }
                    currentBet = newTotal;
                }
                seat.lastAction = "ALL_IN";
                seat.lastActionAmount = newTotal;
            }
        }

        actedThisRound.add(seat.seatIndex);
        actedSinceLastFullRaise.add(seat.seatIndex);
        replayActions.add(action);

        emit(new GameEvent.PlayerActed(
                nextSeq(), handNumber, phase, seat.playerId,
                resolvedType, added, seat.streetContribution, seat.stack,
                seat.stack == 0 && seat.status == PlayerStatus.ALL_IN,
                isFullRaise
        ));

        advanceAfterAction(true);
    }

    private void advanceAfterAction(boolean advanceTurnPointer) {
        // 1. Check if only one player remains in the hand (everyone else folded)
        List<SeatState> inHand = getInHandSeats();
        if (inHand.size() == 1) {
            returnUncalledBet();
            SeatState winner = inHand.get(0);
            long potWon = calculateTotalPot();
            winner.stack += potWon;
            emit(new GameEvent.PotAwarded(nextSeq(), handNumber, 0, potWon, winner.playerId, potWon, "Opponents folded"));
            completeHand(false, Collections.unmodifiableList(Arrays.asList(winner.playerId)));
            return;
        }

        // 2. Check if betting round is complete
        if (isBettingRoundComplete()) {
            returnUncalledBet();
            if (phase == GamePhase.RIVER) {
                resolveShowdown();
            } else if (shouldAutoAdvanceAllInRound()) {
                runoutRemainingStreetsAndShowdown();
            } else {
                advanceToNextStreet();
            }
            return;
        }

        // 3. Otherwise advance turn to the next active player
        if (advanceTurnPointer) {
            activeSeat = findNextActiveSeatAfter(activeSeat);
        }
    }

    private boolean isBettingRoundComplete() {
        int activeCount = 0;
        SeatState soleActive = null;
        for (SeatState seat : seats) {
            if (seat != null && seat.status == PlayerStatus.ACTIVE) {
                activeCount++;
                soleActive = seat;
                if (!actedThisRound.contains(seat.seatIndex) || seat.streetContribution < currentBet) {
                    // Check special case: sole active player facing short all-ins with no higher bet
                    if (activeCount == 1 && countActiveSeats() == 1) {
                        return seat.streetContribution >= maxOtherInHandStreetContribution(seat.seatIndex)
                                && seat.streetContribution >= currentBet;
                    }
                    return false;
                }
            }
        }
        if (activeCount == 0) {
            return true;
        }
        if (activeCount == 1 && soleActive != null) {
            return soleActive.streetContribution >= maxOtherInHandStreetContribution(soleActive.seatIndex);
        }
        return true;
    }

    private boolean shouldAutoAdvanceAllInRound() {
        int activeCount = countActiveSeats();
        if (activeCount == 0) {
            return true;
        }
        if (activeCount == 1) {
            for (SeatState seat : seats) {
                if (seat != null && seat.status == PlayerStatus.ACTIVE) {
                    long maxOther = maxOtherInHandStreetContribution(seat.seatIndex);
                    return seat.streetContribution >= maxOther;
                }
            }
        }
        return false;
    }

    private long maxOtherInHandStreetContribution(int excludeSeatIndex) {
        long max = 0;
        for (SeatState seat : seats) {
            if (seat != null && seat.seatIndex != excludeSeatIndex && seat.status.isInHand()) {
                if (seat.streetContribution > max) {
                    max = seat.streetContribution;
                }
            }
        }
        return max;
    }

    private void runoutRemainingStreetsAndShowdown() {
        activeSeat = -1;
        while (phase != GamePhase.RIVER) {
            dealNextCommunityCards();
        }
        resolveShowdown();
    }

    private void advanceToNextStreet() {
        dealNextCommunityCards();
        currentBet = 0;
        lastFullRaiseSize = config.bigBlind();
        actedThisRound.clear();
        actedSinceLastFullRaise.clear();
        for (SeatState seat : seats) {
            if (seat != null) {
                seat.streetContribution = 0;
                if (seat.status == PlayerStatus.ACTIVE) {
                    seat.lastAction = null;
                    seat.lastActionAmount = 0;
                }
            }
        }
        activeSeat = findNextActiveSeatAfter(buttonSeat);
    }

    private void dealNextCommunityCards() {
        deck.burn();
        List<Card> newCards;
        switch (phase) {
            case PRE_FLOP -> {
                phase = GamePhase.FLOP;
                newCards = deck.deal(3);
            }
            case FLOP -> {
                phase = GamePhase.TURN;
                newCards = deck.deal(1);
            }
            case TURN -> {
                phase = GamePhase.RIVER;
                newCards = deck.deal(1);
            }
            default -> throw new IllegalStateException("Cannot deal next street from phase: " + phase);
        }
        communityCards.addAll(newCards);
        emit(new GameEvent.StreetDealt(nextSeq(), handNumber, phase, newCards, new ArrayList<>(communityCards)));
    }

    /**
     * Returns any uncalled excess chips to the single player who contributed more than all others.
     */
    private void returnUncalledBet() {
        SeatState highest = null;
        long maxContrib = -1;
        long secondMax = 0;

        for (SeatState seat : seats) {
            if (seat == null || seat.totalContribution <= 0) {
                continue;
            }
            if (seat.totalContribution > maxContrib) {
                secondMax = Math.max(0, maxContrib);
                maxContrib = seat.totalContribution;
                highest = seat;
            } else if (seat.totalContribution > secondMax) {
                secondMax = seat.totalContribution;
            }
        }
        for (long deadContrib : removedHandContributions.values()) {
            if (deadContrib > secondMax) {
                secondMax = Math.min(deadContrib, maxContrib >= 0 ? maxContrib : deadContrib);
            }
        }

        if (highest != null && maxContrib > secondMax) {
            long excess = maxContrib - secondMax;
            highest.totalContribution -= excess;
            highest.streetContribution = Math.max(0, highest.streetContribution - excess);
            highest.stack += excess;
            emit(new GameEvent.UncalledBetReturned(nextSeq(), handNumber, highest.playerId, excess));
        }
    }

    private void resolveShowdown() {
        phase = GamePhase.SHOWDOWN;
        activeSeat = -1;

        List<SeatState> contenders = getInHandSeats();
        Map<String, HandRank> ranks = new HashMap<>();
        Map<String, Long> wonByPlayer = new HashMap<>();

        // Reveal in clockwise order starting after the button
        int start = buttonSeat;
        for (int i = 0; i < seats.length; i++) {
            int idx = (start + 1 + i) % seats.length;
            SeatState seat = seats[idx];
            if (seat != null && seat.status.isInHand()) {
                Card[] seven = new Card[2 + communityCards.size()];
                seven[0] = seat.holeCards.get(0);
                seven[1] = seat.holeCards.get(1);
                for (int c = 0; c < communityCards.size(); c++) {
                    seven[2 + c] = communityCards.get(c);
                }
                HandRank rank = HandEvaluator.evaluate(seven, seven.length);
                ranks.put(seat.playerId, rank);
                emit(new GameEvent.ShowdownRevealed(
                        nextSeq(), handNumber, seat.playerId,
                        new ArrayList<>(seat.holeCards),
                        rank.category(), rank.description(), rank.bestFive(), rank.score()
                ));
            }
        }

        List<Pot> pots = computePots();
        Set<String> allWinnerIds = new LinkedHashSet<>();

        for (int p = 0; p < pots.size(); p++) {
            Pot pot = pots.get(p);
            int bestScore = Integer.MIN_VALUE;
            for (String pid : pot.eligiblePlayerIds()) {
                int score = ranks.get(pid).score();
                if (score > bestScore) {
                    bestScore = score;
                }
            }

            // Collect winners strictly clockwise after dealer button (odd-chip rule)
            List<SeatState> winners = new ArrayList<>();
            for (int i = 0; i < seats.length; i++) {
                int idx = (buttonSeat + 1 + i) % seats.length;
                SeatState seat = seats[idx];
                if (seat != null && pot.eligiblePlayerIds().contains(seat.playerId)
                        && ranks.get(seat.playerId).score() == bestScore) {
                    winners.add(seat);
                }
            }

            long share = pot.amount() / winners.size();
            long remainder = pot.amount() % winners.size();

            for (int w = 0; w < winners.size(); w++) {
                SeatState winner = winners.get(w);
                long award = share + (w < remainder ? 1 : 0);
                winner.stack += award;
                wonByPlayer.merge(winner.playerId, award, Long::sum);
                allWinnerIds.add(winner.playerId);
                emit(new GameEvent.PotAwarded(
                        nextSeq(), handNumber, p, pot.amount(),
                        winner.playerId, award, ranks.get(winner.playerId).description()
                ));
            }
        }

        showdownHands.clear();
        for (SeatState seat : contenders) {
            HandRank rank = ranks.get(seat.playerId);
            showdownHands.add(new ShowdownHand(
                    seat.playerId,
                    new ArrayList<>(seat.holeCards),
                    rank.category(),
                    rank.description(),
                    rank.bestFive(),
                    wonByPlayer.getOrDefault(seat.playerId, 0L)
            ));
        }

        completeHand(true, new ArrayList<>(allWinnerIds));
    }

    private void completeHand(boolean reachedShowdown, List<String> winnerIds) {
        long totalPot = calculateTotalPot();
        lastWinnerIds.clear();
        lastWinnerIds.addAll(winnerIds);
        activeSeat = -1;
        phase = GamePhase.HAND_COMPLETE;

        emit(new GameEvent.HandCompleted(nextSeq(), handNumber, totalPot, reachedShowdown, winnerIds));
        removedHandContributions.clear();

        for (SeatState seat : seats) {
            if (seat != null && seat.stack == 0 && seat.status != PlayerStatus.ELIMINATED) {
                seat.status = PlayerStatus.ELIMINATED;
                emit(new GameEvent.PlayerEliminated(nextSeq(), handNumber, seat.seatIndex, seat.playerId));
            }
        }
        recordingHand = false;

        lastHandReplay = new HandReplay(
                handNumber,
                lastHandSeed,
                config,
                replayPrevButtonSeat,
                replayInitialSeats,
                new ArrayList<>(replayActions),
                new ArrayList<>(replayEvents)
        );
    }

    // -------------------------------------------------------------------------
    // Views, Snapshots, Events, Replay
    // -------------------------------------------------------------------------

    /**
     * Produces a hidden-information-safe view for a specific player or spectator ({@code null}).
     */
    public PlayerView getPlayerView(String viewerPlayerId) {
        boolean revealAllShowdown = (phase == GamePhase.SHOWDOWN || phase == GamePhase.HAND_COMPLETE)
                && !showdownHands.isEmpty();

        List<SeatView> seatViews = new ArrayList<>(seats.length);
        List<Card> myCards = Collections.emptyList();
        HandEvaluator.CurrentHand myCurrentHand = null;
        LegalActions legal = LegalActions.none();

        for (int i = 0; i < seats.length; i++) {
            SeatState seat = seats[i];
            if (seat == null) {
                continue;
            }
            boolean isViewer = viewerPlayerId != null && viewerPlayerId.equals(seat.playerId);
            boolean showCards = isViewer || (revealAllShowdown && seat.status.isInHand());
            List<Card> visibleCards = showCards ? new ArrayList<>(seat.holeCards) : Collections.emptyList();
            if (isViewer) {
                myCards = visibleCards;
                if (phase != GamePhase.WAITING && seat.status.isInHand() && !seat.holeCards.isEmpty()) {
                    myCurrentHand = HandEvaluator.evaluateCurrentHand(seat.holeCards, communityCards);
                }
                if (phase.isBettingPhase() && activeSeat == i && seat.status == PlayerStatus.ACTIVE) {
                    legal = computeLegalActions(seat);
                }
            }
            seatViews.add(new SeatView(
                    seat.seatIndex,
                    seat.playerId,
                    seat.displayName,
                    seat.isBot,
                    seat.stack,
                    seat.status,
                    seat.sitOutNextHand,
                    seat.streetContribution,
                    seat.totalContribution,
                    i == buttonSeat,
                    i == smallBlindSeat,
                    i == bigBlindSeat,
                    i == activeSeat && phase.isBettingPhase(),
                    !seat.holeCards.isEmpty(),
                    visibleCards,
                    seat.lastAction,
                    seat.lastActionAmount
            ));
        }

        List<Pot> pots = computePots();
        long totalPot = phase == GamePhase.HAND_COMPLETE ? 0 : calculateTotalPot();
        return new PlayerView(
                config.tableId(),
                viewerPlayerId,
                config,
                handNumber,
                phase,
                buttonSeat,
                smallBlindSeat,
                bigBlindSeat,
                activeSeat,
                activePlayerId(),
                currentBet,
                lastFullRaiseSize,
                totalPot,
                pots,
                new ArrayList<>(communityCards),
                myCards,
                myCurrentHand,
                seatViews,
                legal,
                new ArrayList<>(showdownHands),
                new ArrayList<>(lastWinnerIds)
        );
    }

    /**
     * Produces the full authoritative table snapshot including hidden cards.
     * For server persistence/replay/debug only.
     */
    public TableSnapshot getSnapshot() {
        List<TableSnapshot.FullSeatSnapshot> seatSnaps = new ArrayList<>();
        for (SeatState seat : seats) {
            if (seat == null) {
                continue;
            }
            seatSnaps.add(new TableSnapshot.FullSeatSnapshot(
                    seat.seatIndex, seat.playerId, seat.displayName, seat.isBot,
                    seat.stack, seat.status, seat.sitOutNextHand,
                    seat.streetContribution, seat.totalContribution,
                    new ArrayList<>(seat.holeCards), seat.lastAction, seat.lastActionAmount
            ));
        }
        return new TableSnapshot(
                config.tableId(),
                config,
                handNumber,
                lastHandSeed,
                phase,
                buttonSeat,
                smallBlindSeat,
                bigBlindSeat,
                activeSeat,
                currentBet,
                lastFullRaiseSize,
                calculateTotalPot(),
                computePots(),
                new ArrayList<>(communityCards),
                seatSnaps,
                new ArrayList<>(showdownHands),
                new ArrayList<>(lastWinnerIds)
        );
    }

    public List<GameEvent> drainEvents() {
        if (pendingEvents.isEmpty()) {
            return Collections.emptyList();
        }
        List<GameEvent> drained = new ArrayList<>(pendingEvents);
        pendingEvents.clear();
        return drained;
    }

    public HandReplay lastHandReplay() {
        return lastHandReplay;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private List<Pot> computePots() {
        List<PotCalculator.Contribution> contribs = new ArrayList<>();
        for (SeatState seat : seats) {
            if (seat != null && seat.totalContribution > 0) {
                contribs.add(new PotCalculator.Contribution(
                        seat.playerId,
                        seat.totalContribution,
                        seat.status == PlayerStatus.FOLDED || seat.status == PlayerStatus.SITTING_OUT
                ));
            }
        }
        for (var dead : removedHandContributions.entrySet()) {
            if (dead.getValue() > 0) {
                contribs.add(new PotCalculator.Contribution(dead.getKey(), dead.getValue(), true));
            }
        }
        return PotCalculator.calculate(contribs);
    }

    private long calculateTotalPot() {
        long sum = 0;
        for (SeatState seat : seats) {
            if (seat != null) {
                sum += seat.totalContribution;
            }
        }
        for (long deadContrib : removedHandContributions.values()) {
            sum += deadContrib;
        }
        return sum;
    }

    private List<SeatState> getInHandSeats() {
        List<SeatState> result = new ArrayList<>();
        for (SeatState seat : seats) {
            if (seat != null && seat.status.isInHand()) {
                result.add(seat);
            }
        }
        return result;
    }

    private int countActiveSeats() {
        int count = 0;
        for (SeatState seat : seats) {
            if (seat != null && seat.status == PlayerStatus.ACTIVE) {
                count++;
            }
        }
        return count;
    }

    private int findNextEligibleSeatAfter(int startSeat) {
        int start = (startSeat < 0) ? seats.length - 1 : startSeat;
        for (int i = 1; i <= seats.length; i++) {
            int idx = (start + i) % seats.length;
            SeatState s = seats[idx];
            if (s != null && s.status == PlayerStatus.ACTIVE) {
                return idx;
            }
        }
        return -1;
    }

    private int findNextInHandSeatAfter(int startSeat) {
        int start = (startSeat < 0) ? seats.length - 1 : startSeat;
        for (int i = 1; i <= seats.length; i++) {
            int idx = (start + i) % seats.length;
            SeatState s = seats[idx];
            if (s != null && s.status.isInHand()) {
                return idx;
            }
        }
        return -1;
    }

    private int findNextActiveSeatAfter(int startSeat) {
        int start = (startSeat < 0) ? seats.length - 1 : startSeat;
        for (int i = 1; i <= seats.length; i++) {
            int idx = (start + i) % seats.length;
            SeatState s = seats[idx];
            if (s != null && s.status == PlayerStatus.ACTIVE) {
                return idx;
            }
        }
        return -1;
    }

    private int findActiveAtOrAfter(int candidate) {
        if (candidate < 0) {
            return -1;
        }
        if (seats[candidate] != null && seats[candidate].status == PlayerStatus.ACTIVE) {
            return candidate;
        }
        return findNextActiveSeatAfter(candidate);
    }

    private SeatState findSeatByPlayerId(String playerId) {
        for (SeatState seat : seats) {
            if (seat != null && seat.playerId.equals(playerId)) {
                return seat;
            }
        }
        return null;
    }

    private SeatState requireSeat(String playerId) {
        SeatState seat = findSeatByPlayerId(playerId);
        if (seat == null) {
            throw new GameException("PLAYER_NOT_FOUND", "Player " + playerId + " is not seated at this table");
        }
        return seat;
    }

    private void validateSeatIndex(int seatIndex) {
        if (seatIndex < 0 || seatIndex >= seats.length) {
            throw new GameException("INVALID_SEAT", "Seat index out of range: " + seatIndex);
        }
    }

    private long nextSeq() {
        return ++sequenceNumber;
    }

    private void emit(GameEvent event) {
        pendingEvents.add(event);
        if (recordingHand) {
            replayEvents.add(event);
        }
    }
}
