package io.pokerplatform.backend.service;

import io.pokerplatform.backend.dto.LobbyDtos;
import io.pokerplatform.backend.dto.WsEnvelope;
import io.pokerplatform.backend.store.GameTableRepository;
import io.pokerplatform.backend.store.HandHistoryStore;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.bots.PokerBot;
import io.pokerplatform.engine.game.TableConfig;
import io.pokerplatform.engine.tournament.BlindLevel;
import io.pokerplatform.engine.tournament.BlindStructure;
import io.pokerplatform.engine.tournament.Payout;
import io.pokerplatform.engine.tournament.PrizeStructure;
import io.pokerplatform.engine.tournament.TableBalancer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Coordinates both Sit & Go (single table) and Multi-Table Tournaments (MTT) with
 * blind progression, player eliminations, table balancing, table breaking, final table
 * consolidation, and virtual prize payouts.
 */
public final class TournamentRoom {
    private static final Logger log = LoggerFactory.getLogger(TournamentRoom.class);

    public enum Status {
        REGISTERING,
        RUNNING,
        COMPLETED
    }

    private static final class Entry {
        final String playerId;
        final String displayName;
        final boolean isBot;
        final PokerBot botInstance;
        long chips;
        boolean eliminated;
        int finishPlace;
        long prizeChips;
        String currentTableId;

        Entry(String playerId, String displayName, boolean isBot, PokerBot botInstance, long startingStack) {
            this.playerId = playerId;
            this.displayName = displayName;
            this.isBot = isBot;
            this.botInstance = botInstance;
            this.chips = startingStack;
        }
    }

    private final Object lock = new Object();
    private final String tournamentId;
    private final String name;
    private final String type; // SNG or MTT
    private final int maxPlayers;
    private final int playersPerTable;
    private final long startingStack;
    private final String blindSpeed;
    private final BlindStructure blindStructure;

    private final PlayerSessionManager sessionManager;
    private final GameTableRepository tableRepository;
    private final HandHistoryStore handHistoryStore;
    private final ScheduledExecutorService scheduler;
    private final Consumer<TournamentRoom> onUpdated;

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, TableRoom> tables = new LinkedHashMap<>();
    private final Random rng = new Random();

    private Status status = Status.REGISTERING;
    private int currentLevelIndex = 0;
    private long levelEndsAtMs = 0;
    private int nextEliminationPlace = 0;
    private ScheduledFuture<?> levelTimerTask;
    private List<Payout> payouts = List.of();

    public TournamentRoom(
            String tournamentId,
            String name,
            String type,
            int maxPlayers,
            int playersPerTable,
            long startingStack,
            String blindSpeed,
            PlayerSessionManager sessionManager,
            GameTableRepository tableRepository,
            HandHistoryStore handHistoryStore,
            ScheduledExecutorService scheduler,
            Consumer<TournamentRoom> onUpdated
    ) {
        this.tournamentId = tournamentId;
        this.name = name;
        this.type = type.toUpperCase();
        this.maxPlayers = Math.max(2, maxPlayers);
        this.playersPerTable = Math.clamp(playersPerTable, 2, 9);
        this.startingStack = Math.max(200, startingStack);
        this.blindSpeed = blindSpeed == null ? "TURBO" : blindSpeed.toUpperCase();
        this.blindStructure = BlindStructure.fromSpeed(this.blindSpeed);
        this.sessionManager = sessionManager;
        this.tableRepository = tableRepository;
        this.handHistoryStore = handHistoryStore;
        this.scheduler = scheduler;
        this.onUpdated = onUpdated;
        this.payouts = PrizeStructure.calculate(this.maxPlayers, this.maxPlayers * this.startingStack);
    }

    public String tournamentId() {
        return tournamentId;
    }

    public String name() {
        return name;
    }

    public String type() {
        return type;
    }

    public Status status() {
        return status;
    }

    public List<String> tableIds() {
        synchronized (lock) {
            return List.copyOf(tables.keySet());
        }
    }

    public String firstTableIdFor(String playerId) {
        synchronized (lock) {
            Entry e = entries.get(playerId);
            if (e != null && e.currentTableId != null) {
                return e.currentTableId;
            }
            return tables.keySet().stream().findFirst().orElse(null);
        }
    }

    public void registerHuman(String playerId, String displayName) {
        synchronized (lock) {
            if (status != Status.REGISTERING) {
                throw new IllegalStateException("Tournament registration is closed");
            }
            if (entries.containsKey(playerId)) {
                return;
            }
            if (entries.size() >= maxPlayers) {
                throw new IllegalStateException("Tournament is full");
            }
            entries.put(playerId, new Entry(playerId, displayName, false, null, startingStack));
            var rec = sessionManager.getByPlayerId(playerId);
            if (rec != null) {
                rec.setActiveTournamentId(tournamentId);
            }
            if (entries.size() >= maxPlayers) {
                startLocked();
            } else {
                broadcastUpdate();
            }
        }
    }

    public void unregisterHuman(String playerId) {
        synchronized (lock) {
            if (status != Status.REGISTERING) {
                throw new IllegalStateException("Cannot unregister after tournament has started");
            }
            entries.remove(playerId);
            var rec = sessionManager.getByPlayerId(playerId);
            if (rec != null && tournamentId.equals(rec.activeTournamentId())) {
                rec.setActiveTournamentId(null);
            }
            broadcastUpdate();
        }
    }

    public void fillWithBots(int count, String botType) {
        synchronized (lock) {
            if (status != Status.REGISTERING) {
                return;
            }
            int remaining = maxPlayers - entries.size();
            int toAdd = Math.clamp(count, 0, remaining);
            for (int i = 0; i < toAdd; i++) {
                String botId = "tbot-" + tournamentId.substring(0, Math.min(6, tournamentId.length())) + "-" + entries.size() + "-" + Long.toHexString(rng.nextInt() & 0xFFFF);
                String chosenType = (botType == null || botType.equalsIgnoreCase("MIXED"))
                        ? switch (i % 4) {
                    case 0 -> "TAG";
                    case 1 -> "LAG";
                    case 2 -> "BALANCED";
                    default -> "RANDOM";
                }
                        : botType;
                PokerBot bot = BotRegistry.create(chosenType, botId, BotRegistry.nextBotName(), rng.nextLong());
                entries.put(botId, new Entry(botId, bot.name(), true, bot, startingStack));
            }
            broadcastUpdate();
        }
    }

    public void start() {
        synchronized (lock) {
            startLocked();
        }
    }

    private void startLocked() {
        if (status != Status.REGISTERING) {
            return;
        }
        if (entries.size() < 2) {
            // Auto-fill at least 1 bot if a solo user hits Start
            fillWithBots(Math.max(1, maxPlayers - entries.size()), "MIXED");
        }
        if (entries.size() < 2) {
            throw new IllegalStateException("Need at least 2 players to start tournament");
        }

        status = Status.RUNNING;
        currentLevelIndex = 0;
        nextEliminationPlace = entries.size();
        payouts = PrizeStructure.calculate(entries.size(), entries.size() * startingStack);

        BlindLevel lvl = blindStructure.levelAt(0);
        levelEndsAtMs = System.currentTimeMillis() + lvl.durationSeconds() * 1000L;

        // Calculate number of tables needed (SNG = 1 table; MTT = ceil(n / playersPerTable))
        int tableCount = "SNG".equals(type)
                ? 1
                : Math.max(1, (int) Math.ceil((double) entries.size() / playersPerTable));

        List<TableRoom> created = new ArrayList<>();
        for (int i = 0; i < tableCount; i++) {
            String tid = tournamentId + "-t" + (i + 1);
            String tName = name + " • Table " + (i + 1);
            TableConfig cfg = TableConfig.tournament(tid, playersPerTable, lvl.smallBlind(), lvl.bigBlind(), lvl.ante(), startingStack);
            TableRoom room = new TableRoom(
                    tName,
                    type,
                    tournamentId,
                    cfg,
                    true,
                    sessionManager,
                    handHistoryStore,
                    scheduler,
                    r -> syncAndBroadcast(),
                    this::handleEliminations,
                    this::onTableHandFinished,
                    this::clockInfo
            );
            tables.put(tid, room);
            tableRepository.save(room);
            created.add(room);
        }

        // Distribute players evenly across tables
        List<Entry> shuffled = new ArrayList<>(entries.values());
        java.util.Collections.shuffle(shuffled, rng);
        for (int i = 0; i < shuffled.size(); i++) {
            Entry e = shuffled.get(i);
            TableRoom table = created.get(i % created.size());
            e.currentTableId = table.tableId();
            if (e.isBot) {
                table.seatExistingBot(e.botInstance, e.chips);
            } else {
                table.seatPlayer(e.playerId, e.displayName, null, e.chips);
                var rec = sessionManager.getByPlayerId(e.playerId);
                if (rec != null) {
                    rec.setActiveTableId(table.tableId());
                    rec.setActiveTournamentId(tournamentId);
                }
            }
        }

        scheduleNextBlindLevel();
        for (TableRoom room : created) {
            room.startHandManual();
        }
        broadcastUpdate();
    }

    private void scheduleNextBlindLevel() {
        if (levelTimerTask != null) {
            levelTimerTask.cancel(false);
        }
        if (status != Status.RUNNING) {
            return;
        }
        BlindLevel current = blindStructure.levelAt(currentLevelIndex);
        long delaySec = current.durationSeconds();
        levelEndsAtMs = System.currentTimeMillis() + delaySec * 1000L;
        levelTimerTask = scheduler.schedule(this::advanceBlindLevel, delaySec, TimeUnit.SECONDS);
    }

    private void advanceBlindLevel() {
        synchronized (lock) {
            if (status != Status.RUNNING) {
                return;
            }
            if (currentLevelIndex < blindStructure.levels().size() - 1) {
                currentLevelIndex++;
            }
            BlindLevel lvl = blindStructure.levelAt(currentLevelIndex);
            for (TableRoom table : tables.values()) {
                table.updateBlinds(lvl.smallBlind(), lvl.bigBlind(), lvl.ante());
            }
            scheduleNextBlindLevel();
            broadcastUpdate();
        }
    }

    private void handleEliminations(List<String> eliminatedPlayerIds) {
        synchronized (lock) {
            for (String pid : eliminatedPlayerIds) {
                Entry entry = entries.get(pid);
                if (entry == null || entry.eliminated) {
                    continue;
                }
                entry.eliminated = true;
                entry.chips = 0;
                entry.finishPlace = nextEliminationPlace--;
                entry.prizeChips = payoutForPlace(entry.finishPlace);
                entry.currentTableId = null;
            }
            syncStacksFromTables();
            checkCompletionLocked();
            broadcastUpdate();
        }
    }

    private void onTableHandFinished() {
        synchronized (lock) {
            if (status != Status.RUNNING) {
                return;
            }
            for (TableRoom table : tables.values()) {
                table.removeEliminatedPlayers();
            }
            syncStacksFromTables();
            if (checkCompletionLocked()) {
                broadcastUpdate();
                return;
            }
            rebalanceTablesLocked();
            broadcastUpdate();
        }
    }

    private void rebalanceTablesLocked() {
        if (tables.size() <= 1) {
            return;
        }
        List<TableBalancer.TableLoad> loads = tables.values().stream()
                .map(t -> new TableBalancer.TableLoad(t.tableId(), t.playersWithChipsCount(), t.maxSeats(), t.isHandInProgress()))
                .toList();

        TableBalancer.BalancePlan plan = TableBalancer.plan(loads, playersPerTable);
        if (plan.isEmpty()) {
            return;
        }

        // Break redundant tables toward final table
        for (TableBalancer.BreakInstruction brk : plan.tablesToBreak()) {
            TableRoom victim = tables.get(brk.tableId());
            if (victim == null || victim.isHandInProgress()) {
                continue;
            }
            List<TableRoom> destinations = tables.values().stream()
                    .filter(t -> !t.tableId().equals(victim.tableId()))
                    .sorted(Comparator.comparingInt(TableRoom::playersWithChipsCount))
                    .toList();
            if (destinations.isEmpty()) {
                continue;
            }
            var seatsToMove = victim.activeSeatsSnapshot();
            for (io.pokerplatform.engine.view.TableSnapshot.FullSeatSnapshot seat : seatsToMove) {
                TableRoom dest = destinations.stream()
                        .filter(d -> d.occupiedCount() < d.maxSeats())
                        .min(Comparator.comparingInt(TableRoom::occupiedCount))
                        .orElse(null);
                if (dest == null) {
                    break;
                }
                movePlayerBetweenTables(seat.playerId(), victim, dest);
            }
            if (victim.occupiedCount() == 0) {
                victim.cancelScheduled();
                tables.remove(victim.tableId());
                tableRepository.deleteById(victim.tableId());
                log.info("Tournament {} broke table {}; remaining tables={}", tournamentId, victim.tableId(), tables.size());
            }
        }

        // Move single players to balance uneven tables
        for (TableBalancer.MoveInstruction move : plan.moves()) {
            TableRoom from = tables.get(move.fromTableId());
            TableRoom to = tables.get(move.toTableId());
            if (from == null || to == null || from.isHandInProgress() || to.occupiedCount() >= to.maxSeats()) {
                continue;
            }
            var candidates = from.activeSeatsSnapshot();
            if (candidates.isEmpty()) {
                continue;
            }
            var chosen = candidates.getLast();
            movePlayerBetweenTables(chosen.playerId(), from, to);
        }
    }

    private void movePlayerBetweenTables(String playerId, TableRoom from, TableRoom to) {
        Entry entry = entries.get(playerId);
        if (entry == null) {
            return;
        }
        long stack = from.leavePlayer(playerId);
        if (stack <= 0) {
            return;
        }
        entry.chips = stack;
        entry.currentTableId = to.tableId();
        if (entry.isBot) {
            to.seatExistingBot(entry.botInstance, stack);
        } else {
            to.seatPlayer(entry.playerId, entry.displayName, null, stack);
            var rec = sessionManager.getByPlayerId(entry.playerId);
            if (rec != null) {
                rec.setActiveTableId(to.tableId());
            }
            to.sendStateTo(entry.playerId);
        }
    }

    private boolean checkCompletionLocked() {
        List<Entry> alive = entries.values().stream().filter(e -> !e.eliminated).toList();
        if (alive.size() <= 1 && status == Status.RUNNING) {
            status = Status.COMPLETED;
            if (levelTimerTask != null) {
                levelTimerTask.cancel(false);
                levelTimerTask = null;
            }
            if (alive.size() == 1) {
                Entry winner = alive.getFirst();
                winner.finishPlace = 1;
                winner.prizeChips = payoutForPlace(1);
            }
            for (TableRoom table : tables.values()) {
                table.cancelScheduled();
            }
            log.info("Tournament {} completed!", name);
            return true;
        }
        return false;
    }

    private void syncStacksFromTables() {
        Map<String, Long> chipsById = new HashMap<>();
        for (TableRoom table : tables.values()) {
            for (var seat : table.snapshot().seats()) {
                chipsById.put(seat.playerId(), seat.stack());
            }
        }
        for (Entry e : entries.values()) {
            if (!e.eliminated && chipsById.containsKey(e.playerId)) {
                e.chips = chipsById.get(e.playerId);
            }
        }
    }

    private long payoutForPlace(int place) {
        for (Payout p : payouts) {
            if (p.place() == place) {
                return p.chips();
            }
        }
        return 0;
    }

    private TableRoom.TournamentClockInfo clockInfo() {
        synchronized (lock) {
            long sec = status == Status.RUNNING ? Math.max(0, (levelEndsAtMs - System.currentTimeMillis()) / 1000L) : 0;
            return new TableRoom.TournamentClockInfo(currentLevelIndex + 1, sec, status.name());
        }
    }

    private void syncAndBroadcast() {
        synchronized (lock) {
            syncStacksFromTables();
        }
        if (onUpdated != null) {
            onUpdated.accept(this);
        }
    }

    public void broadcastUpdate() {
        LobbyDtos.TournamentSummary summary = toSummary();
        sessionManager.broadcastAll(WsEnvelope.OutboundMessage.of("TOURNAMENT_UPDATE", summary));
        if (onUpdated != null) {
            onUpdated.accept(this);
        }
    }

    public LobbyDtos.TournamentSummary toSummary() {
        synchronized (lock) {
            BlindLevel lvl = blindStructure.levelAt(currentLevelIndex);
            long nextSec = status == Status.RUNNING ? Math.max(0, (levelEndsAtMs - System.currentTimeMillis()) / 1000L) : 0;
            int remaining = (int) entries.values().stream().filter(e -> !e.eliminated).count();
            long prizePool = entries.size() * startingStack;

            List<LobbyDtos.TournamentPlayerRow> rows = entries.values().stream()
                    .map(e -> new LobbyDtos.TournamentPlayerRow(
                            e.playerId,
                            e.displayName,
                            e.isBot,
                            e.chips,
                            e.eliminated ? "ELIMINATED" : (status == Status.COMPLETED && e.finishPlace == 1 ? "CHAMPION" : "ALIVE"),
                            e.finishPlace,
                            e.prizeChips,
                            e.currentTableId
                    ))
                    .sorted((a, b) -> {
                        if (a.finishPlace() > 0 && b.finishPlace() > 0) {
                            return Integer.compare(a.finishPlace(), b.finishPlace());
                        }
                        if (a.finishPlace() > 0) return 1;
                        if (b.finishPlace() > 0) return -1;
                        return Long.compare(b.chips(), a.chips());
                    })
                    .toList();

            return new LobbyDtos.TournamentSummary(
                    tournamentId,
                    name,
                    type,
                    status.name(),
                    maxPlayers,
                    playersPerTable,
                    entries.size(),
                    remaining,
                    startingStack,
                    prizePool,
                    blindSpeed,
                    currentLevelIndex + 1,
                    lvl,
                    nextSec,
                    List.copyOf(tables.keySet()),
                    payouts,
                    rows,
                    entries.values().stream().filter(e -> !e.isBot).map(e -> e.playerId).toList()
            );
        }
    }
}
