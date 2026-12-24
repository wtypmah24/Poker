package io.pokerplatform.backend.service;

import io.pokerplatform.backend.dto.HandHistoryDtos;
import io.pokerplatform.backend.dto.LobbyDtos;
import io.pokerplatform.backend.dto.TableViewDto;
import io.pokerplatform.backend.dto.WsEnvelope;
import io.pokerplatform.backend.store.HandHistoryStore;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.card.Card;
import io.pokerplatform.engine.event.GameEvent;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GameException;
import io.pokerplatform.engine.game.GamePhase;
import io.pokerplatform.engine.game.LegalActions;
import io.pokerplatform.engine.game.PlayerAction;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.game.TableEngine;
import io.pokerplatform.engine.stats.HudStats;
import io.pokerplatform.engine.stats.TelemetryTracker;
import io.pokerplatform.engine.view.HandReplay;
import io.pokerplatform.engine.view.PlayerView;
import io.pokerplatform.engine.view.TableSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Thread-safe real-time table coordinator wrapping a pure {@link TableEngine}.
 * Handles bot turn scheduling, auto-dealing, disconnect grace auto-action, action logs,
 * hand history persistence, and per-player hidden-info-safe state broadcasts.
 */
public final class TableRoom {
    private static final Logger log = LoggerFactory.getLogger(TableRoom.class);
    private static final int MAX_LOGS = 40;
    private static final long DISCONNECT_AUTO_ACT_SECONDS = 15;

    private final Object lock = new Object();
    private final String tableId;
    private final String name;
    private final String mode; // CASH, SNG, MTT
    private final String tournamentId;
    private final TableEngine engine;
    private final boolean autoStart;
    private final PlayerSessionManager sessionManager;
    private final HandHistoryStore handHistoryStore;
    private final ScheduledExecutorService scheduler;
    private final Consumer<TableRoom> onStateChanged;
    private final Consumer<List<String>> onPlayersEliminated;
    private final Runnable onHandFinished;
    private final java.util.function.Supplier<TournamentClockInfo> tournamentClockSupplier;

    public record TournamentClockInfo(int level, long nextLevelSeconds, String status) {
        public static final TournamentClockInfo NONE = new TournamentClockInfo(0, 0, null);
    }

    private final Map<String, PokerBot> bots = new HashMap<>();
    private final Map<String, String> displayNames = new HashMap<>();
    private final Set<String> spectators = new HashSet<>();
    private final Deque<TableViewDto.ActionLogEntry> actionLogs = new ArrayDeque<>();
    private final TelemetryTracker telemetry = new TelemetryTracker();
    private final AtomicLong logSeq = new AtomicLong(0);
    private final Random seedRng = new Random();

    private ScheduledFuture<?> scheduledTask;
    private long lastScheduledTurnToken = 0;

    public TableRoom(
            String name,
            String mode,
            String tournamentId,
            TableConfig config,
            boolean autoStart,
            PlayerSessionManager sessionManager,
            HandHistoryStore handHistoryStore,
            ScheduledExecutorService scheduler,
            Consumer<TableRoom> onStateChanged,
            Consumer<List<String>> onPlayersEliminated,
            Runnable onHandFinished,
            java.util.function.Supplier<TournamentClockInfo> tournamentClockSupplier
    ) {
        this.tableId = config.tableId();
        this.name = name;
        this.mode = mode;
        this.tournamentId = tournamentId;
        this.engine = new TableEngine(config);
        this.autoStart = autoStart;
        this.sessionManager = sessionManager;
        this.handHistoryStore = handHistoryStore;
        this.scheduler = scheduler;
        this.onStateChanged = onStateChanged;
        this.onPlayersEliminated = onPlayersEliminated;
        this.onHandFinished = onHandFinished;
        this.tournamentClockSupplier = tournamentClockSupplier;
    }

    public String tableId() { return tableId; }
    public String name() { return name; }
    public String mode() { return mode; }
    public String tournamentId() { return tournamentId; }

    public int seatPlayer(String playerId, String displayName, Integer preferredSeat, Long buyIn) {
        synchronized (lock) {
            return seatPlayerLocked(playerId, displayName, preferredSeat, buyIn);
        }
    }

    /**
     * Atomically seats a player only when no hand is currently in progress.
     * Used for interactive lobby/spectator joins so players cannot jump in mid-hand.
     */
    public int seatPlayerBetweenHands(String playerId, String displayName, Integer preferredSeat, Long buyIn) {
        synchronized (lock) {
            if (engine.phase().isHandInProgress()) {
                throw new GameException("JOIN_ONLY_BETWEEN_HANDS", "You can only take a seat between hands");
            }
            return seatPlayerLocked(playerId, displayName, preferredSeat, buyIn);
        }
    }

    private int seatPlayerLocked(String playerId, String displayName, Integer preferredSeat, Long buyIn) {
        long stack = (buyIn != null && buyIn > 0) ? buyIn : engine.config().startingStack();
        int seatIdx;
        if (preferredSeat != null) {
            engine.seatPlayer(preferredSeat, playerId, displayName, stack, false);
            seatIdx = preferredSeat;
        } else {
            seatIdx = engine.seatPlayerAuto(playerId, displayName, stack, false);
        }
        displayNames.put(playerId, displayName);
        telemetry.registerPlayer(playerId, displayName);
        spectators.remove(playerId);
        drainAndProcessEvents();
        scheduleNextStepIfNeeded();
        broadcastState();
        notifyChanged();
        return seatIdx;
    }

    public PokerBot addBot(String botType, Integer preferredSeat, Long buyIn) {
        synchronized (lock) {
            String botId = "bot-" + Long.toHexString(seedRng.nextLong() & 0xFFFFFFFL);
            String baseName = BotRegistry.nextBotName();
            PokerBot bot = BotRegistry.create(botType, botId, baseName, seedRng.nextLong());
            long stack = (buyIn != null && buyIn > 0) ? buyIn : engine.config().startingStack();
            if (preferredSeat != null) {
                engine.seatPlayer(preferredSeat, bot.id(), bot.name(), stack, true);
            } else {
                engine.seatPlayerAuto(bot.id(), bot.name(), stack, true);
            }
            bots.put(bot.id(), bot);
            displayNames.put(bot.id(), bot.name());
            telemetry.registerPlayer(bot.id(), bot.name());
            drainAndProcessEvents();
            scheduleNextStepIfNeeded();
            broadcastState();
            notifyChanged();
            return bot;
        }
    }

    public void seatExistingBot(PokerBot bot, long stack) {
        synchronized (lock) {
            engine.seatPlayerAuto(bot.id(), bot.name(), stack, true);
            bots.put(bot.id(), bot);
            displayNames.put(bot.id(), bot.name());
            telemetry.registerPlayer(bot.id(), bot.name());
            drainAndProcessEvents();
        }
    }

    public PokerBot getBot(String playerId) {
        synchronized (lock) {
            return bots.get(playerId);
        }
    }

    public void removeBotBySeat(int seatIndex) {
        synchronized (lock) {
            TableSnapshot snap = engine.getSnapshot();
            var target = snap.seats().stream()
                    .filter(s -> s.seatIndex() == seatIndex && s.isBot())
                    .findFirst()
                    .orElse(null);
            if (target != null) {
                bots.remove(target.playerId());
                engine.removePlayer(target.playerId());
                drainAndProcessEvents();
                scheduleNextStepIfNeeded();
                broadcastState();
                notifyChanged();
            }
        }
    }

    public long leavePlayer(String playerId) {
        synchronized (lock) {
            long returned = engine.removePlayer(playerId);
            bots.remove(playerId);
            spectators.remove(playerId);
            drainAndProcessEvents();
            scheduleNextStepIfNeeded();
            broadcastState();
            notifyChanged();
            return returned;
        }
    }

    public void rebuy(String playerId, long amount) {
        synchronized (lock) {
            engine.rebuy(playerId, amount);
            drainAndProcessEvents();
            scheduleNextStepIfNeeded();
            broadcastState();
            notifyChanged();
        }
    }

    public void setSitOut(String playerId, boolean sitOut) {
        synchronized (lock) {
            engine.setSitOut(playerId, sitOut);
            broadcastState();
        }
    }

    public void startHandManual() {
        synchronized (lock) {
            if (!engine.canStartHand()) {
                return;
            }
            cancelScheduled();
            engine.startHand(seedRng.nextLong());
            drainAndProcessEvents();
            scheduleNextStepIfNeeded();
            broadcastState();
            notifyChanged();
        }
    }

    public void applyPlayerAction(String playerId, ActionType type, long amount) {
        synchronized (lock) {
            engine.applyAction(new PlayerAction(playerId, type, amount));
            drainAndProcessEvents();
            scheduleNextStepIfNeeded();
            broadcastState();
            notifyChanged();
        }
    }

    public void updateBlinds(long sb, long bb, long ante) {
        synchronized (lock) {
            engine.updateBlinds(sb, bb, ante);
            drainAndProcessEvents();
            broadcastState();
            notifyChanged();
        }
    }

    public void addSpectator(String playerId) {
        synchronized (lock) {
            if (!isSeated(playerId)) {
                spectators.add(playerId);
            }
            sendStateTo(playerId);
        }
    }

    public void removeSpectator(String playerId) {
        synchronized (lock) {
            spectators.remove(playerId);
        }
    }

    public boolean isSeated(String playerId) {
        synchronized (lock) {
            return engine.getSnapshot().seats().stream().anyMatch(s -> s.playerId().equals(playerId));
        }
    }

    public boolean isHandInProgress() {
        synchronized (lock) {
            return engine.phase().isHandInProgress();
        }
    }

    public int occupiedCount() {
        synchronized (lock) {
            return engine.occupiedCount();
        }
    }

    public int playersWithChipsCount() {
        synchronized (lock) {
            return engine.countPlayersWithChips();
        }
    }

    public int maxSeats() {
        return engine.config().maxSeats();
    }

    public List<TableSnapshot.FullSeatSnapshot> activeSeatsSnapshot() {
        synchronized (lock) {
            return engine.getSnapshot().seats().stream()
                    .filter(s -> s.stack() > 0)
                    .toList();
        }
    }

    public TableSnapshot snapshot() {
        synchronized (lock) {
            return engine.getSnapshot();
        }
    }

    public void removeEliminatedPlayers() {
        synchronized (lock) {
            List<String> toRemove = engine.getSnapshot().seats().stream()
                    .filter(s -> s.stack() == 0)
                    .map(TableSnapshot.FullSeatSnapshot::playerId)
                    .toList();
            for (String pid : toRemove) {
                bots.remove(pid);
                try {
                    engine.removePlayer(pid);
                } catch (RuntimeException ignored) {
                }
            }
            drainAndProcessEvents();
        }
    }

    public void cancelScheduled() {
        synchronized (lock) {
            if (scheduledTask != null) {
                scheduledTask.cancel(false);
                scheduledTask = null;
            }
        }
    }

    /**
     * Stops background scheduling and returns all human player and spectator IDs
     * currently associated with this table so callers can notify them on deletion.
     */
    public Set<String> closeAndCollectRecipients() {
        synchronized (lock) {
            cancelScheduled();
            Set<String> recipients = new HashSet<>(spectators);
            for (var seat : engine.getSnapshot().seats()) {
                if (!seat.isBot()) {
                    recipients.add(seat.playerId());
                }
            }
            spectators.clear();
            bots.clear();
            return recipients;
        }
    }

    public List<HudStats> playerStatsSnapshot() {
        synchronized (lock) {
            return buildPlayerStatsLocked();
        }
    }

    public void onPlayerConnectionChanged(String playerId) {
        synchronized (lock) {
            if (isSeated(playerId) || spectators.contains(playerId)) {
                scheduleNextStepIfNeeded();
                broadcastState();
            }
        }
    }

    public void sendStateTo(String playerId) {
        synchronized (lock) {
            TableViewDto dto = buildViewDto(playerId);
            sessionManager.sendToPlayer(playerId, WsEnvelope.OutboundMessage.of("TABLE_STATE", dto));
        }
    }

    public void broadcastState() {
        synchronized (lock) {
            Set<String> recipients = new HashSet<>(spectators);
            for (var seat : engine.getSnapshot().seats()) {
                if (!seat.isBot()) {
                    recipients.add(seat.playerId());
                }
            }
            Set<String> onlineIds = sessionManager.onlinePlayerIds();
            TournamentClockInfo clock = tournamentClockSupplier.get();
            List<TableViewDto.ActionLogEntry> logsCopy = new ArrayList<>(actionLogs);
            List<HudStats> statsCopy = buildPlayerStatsLocked();
            int specCount = spectators.size();

            for (String pid : recipients) {
                if (!onlineIds.contains(pid)) {
                    continue;
                }
                PlayerView pv = engine.getPlayerView(pid);
                TableViewDto dto = TableViewDto.from(
                        pv, name, mode, tournamentId, onlineIds, logsCopy, specCount,
                        clock.level(), clock.nextLevelSeconds(), clock.status(), statsCopy
                );
                sessionManager.sendToPlayer(pid, WsEnvelope.OutboundMessage.of("TABLE_STATE", dto));
            }
        }
    }

    public LobbyDtos.TableSummary toSummary() {
        synchronized (lock) {
            TableSnapshot snap = engine.getSnapshot();
            int botCount = (int) snap.seats().stream().filter(TableSnapshot.FullSeatSnapshot::isBot).count();
            return new LobbyDtos.TableSummary(
                    tableId,
                    name,
                    mode,
                    tournamentId,
                    snap.config().smallBlind(),
                    snap.config().bigBlind(),
                    snap.config().ante(),
                    snap.config().startingStack(),
                    snap.config().maxSeats(),
                    snap.seats().size(),
                    botCount,
                    spectators.size(),
                    snap.phase().name(),
                    snap.handNumber(),
                    snap.phase() == GamePhase.HAND_COMPLETE ? 0 : snap.totalPot()
            );
        }
    }

    private TableViewDto buildViewDto(String viewerPlayerId) {
        PlayerView pv = engine.getPlayerView(viewerPlayerId);
        TournamentClockInfo clock = tournamentClockSupplier.get();
        return TableViewDto.from(
                pv, name, mode, tournamentId,
                sessionManager.onlinePlayerIds(),
                new ArrayList<>(actionLogs),
                spectators.size(),
                clock.level(), clock.nextLevelSeconds(), clock.status(),
                buildPlayerStatsLocked()
        );
    }

    private void scheduleNextStepIfNeeded() {
        cancelScheduled();
        GamePhase phase = engine.phase();

        if (!phase.isHandInProgress()) {
            if (autoStart && engine.canStartHand()) {
                boolean hasHuman = engine.getSnapshot().seats().stream().anyMatch(s -> !s.isBot());
                boolean hasAudience = hasHuman || !spectators.isEmpty();
                long delayMs = hasAudience ? 3200 : 1400;
                long token = ++lastScheduledTurnToken;
                scheduledTask = scheduler.schedule(() -> runAutoStart(token), delayMs, TimeUnit.MILLISECONDS);
            }
            return;
        }

        if (phase.isBettingPhase()) {
            String activeId = engine.activePlayerId();
            if (activeId == null) {
                return;
            }
            PokerBot bot = bots.get(activeId);
            if (bot != null) {
                boolean hasHuman = engine.getSnapshot().seats().stream().anyMatch(s -> !s.isBot());
                long delayMs = hasHuman ? (500 + seedRng.nextInt(450)) : (420 + seedRng.nextInt(260));
                long token = ++lastScheduledTurnToken;
                scheduledTask = scheduler.schedule(() -> runBotTurn(token, bot), delayMs, TimeUnit.MILLISECONDS);
                return;
            }

            // If active human is disconnected, schedule auto-check/fold after grace period
            var player = sessionManager.getByPlayerId(activeId);
            if (player != null && !player.isOnline()) {
                long token = ++lastScheduledTurnToken;
                scheduledTask = scheduler.schedule(
                        () -> runDisconnectTimeout(token, activeId),
                        DISCONNECT_AUTO_ACT_SECONDS,
                        TimeUnit.SECONDS
                );
            }
        }
    }

    private void runAutoStart(long token) {
        try {
            synchronized (lock) {
                if (token != lastScheduledTurnToken || !autoStart || !engine.canStartHand()) {
                    return;
                }
                engine.startHand(seedRng.nextLong());
                drainAndProcessEvents();
                scheduleNextStepIfNeeded();
                broadcastState();
                notifyChanged();
            }
        } catch (RuntimeException e) {
            log.warn("Auto-start error on table {}: {}", tableId, e.getMessage());
        }
    }

    private void runBotTurn(long token, PokerBot bot) {
        try {
            synchronized (lock) {
                if (token != lastScheduledTurnToken || !engine.phase().isBettingPhase()) {
                    return;
                }
                if (!bot.id().equals(engine.activePlayerId())) {
                    return;
                }
                PlayerView view = engine.getPlayerView(bot.id());
                PlayerAction action = bot.decide(view);
                engine.applyAction(action);
                drainAndProcessEvents();
                scheduleNextStepIfNeeded();
                broadcastState();
                notifyChanged();
            }
        } catch (RuntimeException e) {
            log.warn("Bot {} error on table {}: {}", bot.name(), tableId, e.getMessage());
            // Fallback safe action so table never stalls
            try {
                synchronized (lock) {
                    if (bot.id().equals(engine.activePlayerId()) && engine.phase().isBettingPhase()) {
                        LegalActions legal = engine.getLegalActions(bot.id());
                        PlayerAction fallback = legal.canCheck() ? PlayerAction.check(bot.id()) : PlayerAction.fold(bot.id());
                        engine.applyAction(fallback);
                        drainAndProcessEvents();
                        scheduleNextStepIfNeeded();
                        broadcastState();
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void runDisconnectTimeout(long token, String playerId) {
        try {
            synchronized (lock) {
                if (token != lastScheduledTurnToken || !engine.phase().isBettingPhase()) {
                    return;
                }
                if (!playerId.equals(engine.activePlayerId())) {
                    return;
                }
                var player = sessionManager.getByPlayerId(playerId);
                if (player != null && player.isOnline()) {
                    return;
                }
                LegalActions legal = engine.getLegalActions(playerId);
                PlayerAction auto = legal.canCheck() ? PlayerAction.check(playerId) : PlayerAction.fold(playerId);
                appendLog(engine.handNumber(), "SYSTEM", nameOf(playerId) + " timed out (disconnected) → " + auto.type());
                engine.applyAction(auto);
                drainAndProcessEvents();
                scheduleNextStepIfNeeded();
                broadcastState();
                notifyChanged();
            }
        } catch (RuntimeException e) {
            log.debug("Disconnect timeout skipped on {}: {}", tableId, e.getMessage());
        }
    }

    private void drainAndProcessEvents() {
        List<GameEvent> events = engine.drainEvents();
        List<String> eliminatedIds = new ArrayList<>();
        boolean completed = false;

        for (GameEvent event : events) {
            switch (event) {
                case GameEvent.PlayerSeated e -> {
                    displayNames.put(e.playerId(), e.displayName());
                    appendLog(e.handNumber(), "SEAT", e.displayName() + " sat down with " + e.stack());
                }
                case GameEvent.PlayerLeft e -> appendLog(e.handNumber(), "SEAT", nameOf(e.playerId()) + " left the table");
                case GameEvent.PlayerRebought e -> appendLog(e.handNumber(), "CHIP", nameOf(e.playerId()) + " rebought +" + e.amount());
                case GameEvent.BlindsChanged e -> appendLog(e.handNumber(), "BLIND", "Blinds → " + e.smallBlind() + "/" + e.bigBlind() + (e.ante() > 0 ? " (ante " + e.ante() + ")" : ""));
                case GameEvent.HandStarted e -> appendLog(e.handNumber(), "HAND", "— Hand #" + e.handNumber() + " started (" + e.smallBlind() + "/" + e.bigBlind() + ") —");
                case GameEvent.BlindPosted e -> appendLog(e.handNumber(), "BLIND", nameOf(e.playerId()) + " posted " + e.blindType() + " " + e.amount());
                case GameEvent.HoleCardsDealt ignored -> { /* private event; never logged publicly */ }
                case GameEvent.PlayerActed e -> {
                    String verb = switch (e.action()) {
                        case FOLD -> "folded";
                        case CHECK -> "checked";
                        case CALL -> "called " + e.addedAmount();
                        case BET -> "bet " + e.totalStreetBet();
                        case RAISE -> "raised to " + e.totalStreetBet();
                        case ALL_IN -> "moved ALL-IN (" + e.totalStreetBet() + ")";
                    };
                    appendLog(e.handNumber(), "ACTION", nameOf(e.playerId()) + " " + verb);
                }
                case GameEvent.StreetDealt e -> {
                    String cards = e.newCards().stream().map(Card::code).reduce((a, b) -> a + " " + b).orElse("");
                    appendLog(e.handNumber(), "STREET", e.phase().name() + ": " + cards);
                }
                case GameEvent.UncalledBetReturned e -> appendLog(e.handNumber(), "CHIP", "Uncalled bet " + e.amount() + " returned to " + nameOf(e.playerId()));
                case GameEvent.ShowdownRevealed e -> appendLog(e.handNumber(), "SHOWDOWN", nameOf(e.playerId()) + " shows " + e.description());
                case GameEvent.PotAwarded e -> appendLog(e.handNumber(), "WIN", nameOf(e.playerId()) + " won " + e.awardedAmount() + (e.potIndex() > 0 ? " (Side Pot #" + e.potIndex() + ")" : ""));
                case GameEvent.PlayerEliminated e -> {
                    eliminatedIds.add(e.playerId());
                    appendLog(e.handNumber(), "ELIM", nameOf(e.playerId()) + " was eliminated!");
                }
                case GameEvent.HandCompleted ignored -> completed = true;
            }
        }

        if (completed) {
            recordHandTelemetry();
            recordHandHistory();
            if (!eliminatedIds.isEmpty() && onPlayersEliminated != null) {
                onPlayersEliminated.accept(eliminatedIds);
            }
            if (onHandFinished != null) {
                onHandFinished.run();
            }
        }
    }

    private void recordHandTelemetry() {
        HandReplay replay = engine.lastHandReplay();
        if (replay == null) {
            return;
        }
        List<String> winners = List.of();
        for (GameEvent event : replay.events()) {
            if (event instanceof GameEvent.HandCompleted hc) {
                winners = hc.winnerIds();
            }
        }
        telemetry.recordWinners(winners);
        telemetry.consumeHandEvents((int) replay.handNumber(), replay.config().bigBlind(), replay.events(), winners);
    }

    private List<HudStats> buildPlayerStatsLocked() {
        Set<String> orderedIds = new LinkedHashSet<>();
        for (var seat : engine.getSnapshot().seats()) {
            orderedIds.add(seat.playerId());
        }
        for (HudStats s : telemetry.snapshotAll()) {
            if (s.handsPlayed() > 0) {
                orderedIds.add(s.playerId());
            }
        }
        List<HudStats> result = new ArrayList<>(orderedIds.size());
        for (String pid : orderedIds) {
            result.add(telemetry.statsFor(pid, nameOf(pid)));
        }
        return result;
    }

    private void recordHandHistory() {
        HandReplay replay = engine.lastHandReplay();
        if (replay == null) {
            return;
        }
        List<String> board = new ArrayList<>();
        List<String> winnerNames = new ArrayList<>();
        String winningHand = "";
        long totalPot = 0;
        boolean showdown = false;
        int actionCount = replay.actions().size();

        List<HandHistoryDtos.ReplayStep> steps = new ArrayList<>();
        int stepIdx = 0;
        List<String> currentBoard = new ArrayList<>();
        String currentPhase = "PRE_FLOP";

        for (GameEvent event : replay.events()) {
            if (event instanceof GameEvent.BlindPosted e) {
                steps.add(new HandHistoryDtos.ReplayStep(++stepIdx, "PRE_FLOP", nameOf(e.playerId()) + " posts " + e.blindType() + " " + e.amount(), List.copyOf(currentBoard), nameOf(e.playerId()), e.blindType(), e.amount()));
            } else if (event instanceof GameEvent.PlayerActed e) {
                currentPhase = e.phase().name();
                long displayAmt = (e.action() == ActionType.BET || e.action() == ActionType.RAISE || e.action() == ActionType.ALL_IN)
                        ? e.totalStreetBet() : e.addedAmount();
                steps.add(new HandHistoryDtos.ReplayStep(++stepIdx, currentPhase, nameOf(e.playerId()) + " " + e.action().name() + (displayAmt > 0 ? " " + displayAmt : ""), List.copyOf(currentBoard), nameOf(e.playerId()), e.action().name(), displayAmt));
            } else if (event instanceof GameEvent.StreetDealt e) {
                currentPhase = e.phase().name();
                currentBoard = e.board().stream().map(Card::code).toList();
                board = currentBoard;
                steps.add(new HandHistoryDtos.ReplayStep(++stepIdx, currentPhase, currentPhase + " dealt: " + String.join(" ", currentBoard), List.copyOf(currentBoard), null, "DEAL", 0));
            } else if (event instanceof GameEvent.PotAwarded e) {
                String wName = nameOf(e.playerId());
                if (!winnerNames.contains(wName)) {
                    winnerNames.add(wName);
                }
                if (winningHand.isEmpty() && e.winningHandDescription() != null) {
                    winningHand = e.winningHandDescription();
                }
                steps.add(new HandHistoryDtos.ReplayStep(++stepIdx, "SHOWDOWN", wName + " wins " + e.awardedAmount() + " (" + e.winningHandDescription() + ")", List.copyOf(currentBoard), wName, "WIN", e.awardedAmount()));
            } else if (event instanceof GameEvent.HandCompleted e) {
                totalPot = e.totalPot();
                showdown = e.reachedShowdown();
            }
        }

        HandHistoryDtos.HandSummary summary = new HandHistoryDtos.HandSummary(
                tableId, replay.handNumber(), replay.seed(), totalPot,
                board, winnerNames, winningHand, showdown, actionCount
        );
        HandHistoryDtos.HandReplayDto replayDto = new HandHistoryDtos.HandReplayDto(
                tableId, replay.handNumber(), replay.seed(),
                replay.config().smallBlind(), replay.config().bigBlind(),
                totalPot, board, steps, winnerNames
        );
        handHistoryStore.record(tableId, new HandHistoryDtos.StoredHand(summary, replayDto));
    }

    private void appendLog(long handNo, String kind, String message) {
        actionLogs.addLast(new TableViewDto.ActionLogEntry(logSeq.incrementAndGet(), handNo, kind, message));
        while (actionLogs.size() > MAX_LOGS) {
            actionLogs.removeFirst();
        }
    }

    private String nameOf(String playerId) {
        String name = displayNames.get(playerId);
        if (name != null) {
            return name;
        }
        var record = sessionManager.getByPlayerId(playerId);
        return record != null ? record.displayName() : playerId;
    }

    private void notifyChanged() {
        if (onStateChanged != null) {
            onStateChanged.accept(this);
        }
    }
}
