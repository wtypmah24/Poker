package io.pokerplatform.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.pokerplatform.backend.dto.HandHistoryDtos;
import io.pokerplatform.backend.dto.LobbyDtos;
import io.pokerplatform.backend.dto.WsEnvelope;
import io.pokerplatform.backend.store.GameTableRepository;
import io.pokerplatform.backend.store.HandHistoryStore;
import io.pokerplatform.backend.store.TournamentRepository;
import io.pokerplatform.bots.BotRegistry;
import io.pokerplatform.engine.game.ActionType;
import io.pokerplatform.engine.game.GameException;
import io.pokerplatform.engine.game.TableConfig;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.WebSocketSession;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Top-level application service coordinating lobby state, cash game tables, tournaments,
 * bot management, hand history, and WebSocket message dispatch.
 */
@Service
public class PokerPlatformService {
    private static final Logger log = LoggerFactory.getLogger(PokerPlatformService.class);

    private final PlayerSessionManager sessionManager;
    private final GameTableRepository tableRepository;
    private final TournamentRepository tournamentRepository;
    private final HandHistoryStore handHistoryStore;
    private final ScheduledExecutorService scheduler;
    private final AtomicLong lastLobbyBroadcastMs = new AtomicLong(0);

    public PokerPlatformService(
            PlayerSessionManager sessionManager,
            GameTableRepository tableRepository,
            TournamentRepository tournamentRepository,
            HandHistoryStore handHistoryStore
    ) {
        this.sessionManager = sessionManager;
        this.tableRepository = tableRepository;
        this.tournamentRepository = tournamentRepository;
        this.handHistoryStore = handHistoryStore;
        this.scheduler = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "poker-scheduler");
            t.setDaemon(true);
            return t;
        });
    }

    @PostConstruct
    public void seedDemoLobby() {
        // 1. Friendly 6-max cash table ready to play against bots immediately
        TableRoom lounge = createCashTableInternal("Emerald Lounge", 10, 20, 2000, 6, true);
        lounge.addBot("BALANCED", 1, 2000L);
        lounge.addBot("TAG", 3, 2000L);

        // 2. High-stakes open cash table for human vs human or custom bots
        createCashTableInternal("Midnight High Stakes", 50, 100, 10000, 6, true);

        // 3. Live bot-vs-bot showcase table for spectating the AI Arena concept
        TableRoom arenaDemo = createCashTableInternal("Bot Arena Showcase", 25, 50, 5000, 6, true);
        arenaDemo.addBot("TAG", 0, 5000L);
        arenaDemo.addBot("LAG", 1, 5000L);
        arenaDemo.addBot("BALANCED", 3, 5000L);
        arenaDemo.addBot("RANDOM", 4, 5000L);

        // 4. Pre-configured Sit & Go tournament
        createTournamentInternal("Turbo Sit & Go (6-max)", "SNG", 6, 6, 1500, "TURBO", 0, "MIXED");

        // 5. Pre-configured Multi-Table Tournament (2 tables of 6)
        createTournamentInternal("Grand Micro MTT (12 players)", "MTT", 12, 6, 2000, "TURBO", 0, "MIXED");

        log.info("Seeded lobby with 3 cash tables and 2 tournaments");
    }

    @PreDestroy
    public void shutdown() {
        for (TableRoom table : tableRepository.findAll()) {
            table.cancelScheduled();
        }
        scheduler.shutdownNow();
    }

    public void handleSocketOpened(WebSocketSession session) {
        sessionManager.registerSocket(session);
    }

    public void handleSocketClosed(WebSocketSession session) {
        PlayerSessionManager.PlayerRecord rec = sessionManager.markDisconnected(session.getId());
        if (rec != null) {
            for (TableRoom table : tableRepository.findAll()) {
                table.onPlayerConnectionChanged(rec.playerId());
            }
            broadcastLobby();
        }
    }

    public void handleMessage(WebSocketSession session, WsEnvelope.InboundMessage msg) {
        if (msg == null || msg.type() == null) {
            sendError(session, null, "BAD_REQUEST", "Missing message type");
            return;
        }
        String type = msg.type().toUpperCase();
        String reqId = msg.requestId();
        JsonNode payload = msg.payload();

        try {
            if ("PING".equals(type)) {
                sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("PONG", reqId, System.currentTimeMillis()));
                return;
            }

            if ("CONNECT".equals(type)) {
                String playerId = text(payload, "playerId");
                String token = text(payload, "sessionToken");
                String displayName = text(payload, "displayName");
                var rec = sessionManager.connectOrReconnect(session, playerId, token, displayName);
                sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply(
                        "CONNECTED", reqId,
                        new LobbyDtos.ConnectedPayload(rec.playerId(), rec.sessionToken(), rec.displayName(), rec.activeTableId(), rec.activeTournamentId())
                ));
                sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.of("LOBBY_UPDATE", buildLobbySnapshot()));
                if (rec.activeTableId() != null) {
                    tableRepository.findById(rec.activeTableId()).ifPresent(t -> t.onPlayerConnectionChanged(rec.playerId()));
                }
                broadcastLobby();
                return;
            }

            var player = sessionManager.getByWsSession(session.getId());
            if (player == null) {
                sendError(session, reqId, "NOT_CONNECTED", "Send CONNECT before " + type);
                return;
            }

            switch (type) {
                case "UPDATE_NAME" -> {
                    String newName = text(payload, "displayName");
                    if (newName != null && !newName.isBlank()) {
                        player.setDisplayName(newName.trim().length() > 24 ? newName.trim().substring(0, 24) : newName.trim());
                        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply(
                                "CONNECTED", reqId,
                                new LobbyDtos.ConnectedPayload(player.playerId(), player.sessionToken(), player.displayName(), player.activeTableId(), player.activeTournamentId())
                        ));
                    }
                }
                case "GET_LOBBY" -> sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("LOBBY_UPDATE", reqId, buildLobbySnapshot()));
                case "CREATE_TABLE" -> handleCreateTable(session, player, reqId, payload);
                case "DELETE_TABLE" -> handleDeleteTable(payload);
                case "JOIN_TABLE" -> handleJoinTable(session, player, reqId, payload);
                case "WATCH_TABLE" -> handleWatchTable(session, player, reqId, payload);
                case "UNWATCH_TABLE" -> handleUnwatchTable(player, payload);
                case "LEAVE_TABLE" -> handleLeaveTable(player, payload);
                case "REBUY" -> handleRebuy(player, payload);
                case "SIT_OUT" -> handleSitOut(player, payload);
                case "ADD_BOT" -> handleAddBot(payload);
                case "REMOVE_BOT" -> handleRemoveBot(payload);
                case "START_HAND" -> handleStartHand(payload);
                case "PLAYER_ACTION" -> handlePlayerAction(player, payload);
                case "GET_HAND_HISTORY" -> handleGetHandHistory(session, reqId, payload);
                case "GET_HAND_REPLAY" -> handleGetHandReplay(session, reqId, payload);
                case "CREATE_TOURNAMENT" -> handleCreateTournament(session, player, reqId, payload);
                case "JOIN_TOURNAMENT" -> handleJoinTournament(session, player, reqId, payload);
                case "LEAVE_TOURNAMENT" -> handleLeaveTournament(player, payload);
                case "FILL_TOURNAMENT_BOTS" -> handleFillTournamentBots(payload);
                case "START_TOURNAMENT" -> handleStartTournament(payload);
                default -> sendError(session, reqId, "UNKNOWN_TYPE", "Unsupported message type: " + type);
            }
        } catch (GameException ge) {
            sendError(session, reqId, ge.code(), ge.getMessage());
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendError(session, reqId, "INVALID_REQUEST", e.getMessage());
        } catch (Exception e) {
            log.warn("Unexpected error handling {}: {}", type, e.getMessage(), e);
            sendError(session, reqId, "SERVER_ERROR", "Internal error: " + e.getMessage());
        }
    }

    private void handleCreateTable(WebSocketSession session, PlayerSessionManager.PlayerRecord player, String reqId, JsonNode p) {
        String name = textOrDefault(p, "name", "Texas Hold'em Table");
        long sb = longOrDefault(p, "smallBlind", 10);
        long bb = longOrDefault(p, "bigBlind", Math.max(sb * 2, 20));
        long stack = longOrDefault(p, "startingStack", bb * 100);
        int maxSeats = (int) longOrDefault(p, "maxSeats", 6);
        boolean autoStart = boolOrDefault(p, "autoStart", true);
        int botCount = (int) longOrDefault(p, "botCount", 0);
        String botType = textOrDefault(p, "botType", "BALANCED");

        TableRoom room = createCashTableInternal(name, sb, bb, stack, maxSeats, autoStart);
        int toAdd = Math.min(botCount, maxSeats);
        for (int i = 0; i < toAdd; i++) {
            String chosen = "MIXED".equalsIgnoreCase(botType)
                    ? switch (i % 4) { case 0 -> "TAG"; case 1 -> "LAG"; case 2 -> "BALANCED"; default -> "RANDOM"; }
                    : botType;
            room.addBot(chosen, null, stack);
        }
        broadcastLobby();
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("TABLE_CREATED", reqId, room.toSummary()));
        if (boolOrDefault(p, "autoJoin", true) && room.occupiedCount() < room.maxSeats()) {
            room.seatPlayer(player.playerId(), player.displayName(), null, stack);
            player.setActiveTableId(room.tableId());
            room.sendStateTo(player.playerId());
        } else {
            room.addSpectator(player.playerId());
        }
    }

    private void handleDeleteTable(JsonNode p) {
        String tableId = text(p, "tableId");
        TableRoom room = requireTable(tableId);
        if (!"CASH".equals(room.mode())) {
            throw new IllegalStateException("Cannot delete a tournament table directly");
        }
        deleteCashTableInternal(room);
    }

    public void deleteCashTableInternal(TableRoom room) {
        tableRepository.deleteById(room.tableId());
        var recipients = room.closeAndCollectRecipients();
        var deletedPayload = WsEnvelope.OutboundMessage.of(
                "TABLE_DELETED",
                new LobbyDtos.TableDeletedPayload(room.tableId(), room.name())
        );
        for (String pid : recipients) {
            var rec = sessionManager.getByPlayerId(pid);
            if (rec != null && room.tableId().equals(rec.activeTableId())) {
                rec.setActiveTableId(null);
            }
            sessionManager.sendToPlayer(pid, deletedPayload);
        }
        broadcastLobby();
        log.info("Deleted cash table {} ({})", room.tableId(), room.name());
    }

    private void handleJoinTable(WebSocketSession session, PlayerSessionManager.PlayerRecord player, String reqId, JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        Integer seat = (p != null && p.hasNonNull("seatIndex")) ? p.get("seatIndex").asInt() : null;
        Long buyIn = (p != null && p.hasNonNull("buyIn")) ? p.get("buyIn").asLong() : null;
        if (!room.isSeated(player.playerId())) {
            room.seatPlayerBetweenHands(player.playerId(), player.displayName(), seat, buyIn);
        }
        player.setActiveTableId(room.tableId());
        room.sendStateTo(player.playerId());
        broadcastLobby();
    }

    private void handleWatchTable(WebSocketSession session, PlayerSessionManager.PlayerRecord player, String reqId, JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        room.addSpectator(player.playerId());
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("WATCHING_TABLE", reqId, room.toSummary()));
    }

    private void handleUnwatchTable(PlayerSessionManager.PlayerRecord player, JsonNode p) {
        tableRepository.findById(text(p, "tableId")).ifPresent(t -> t.removeSpectator(player.playerId()));
    }

    private void handleLeaveTable(PlayerSessionManager.PlayerRecord player, JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        if (room.isSeated(player.playerId())) {
            room.leavePlayer(player.playerId());
        } else {
            room.removeSpectator(player.playerId());
        }
        if (room.tableId().equals(player.activeTableId())) {
            player.setActiveTableId(null);
        }
        broadcastLobby();
    }

    private void handleRebuy(PlayerSessionManager.PlayerRecord player, JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        long amount = longOrDefault(p, "amount", room.toSummary().startingStack());
        room.rebuy(player.playerId(), amount);
    }

    private void handleSitOut(PlayerSessionManager.PlayerRecord player, JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        boolean sitOut = boolOrDefault(p, "sitOut", false);
        room.setSitOut(player.playerId(), sitOut);
    }

    private void handleAddBot(JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        if (!"CASH".equals(room.mode())) {
            throw new IllegalStateException("Cannot add bots directly to a running tournament table");
        }
        String botType = textOrDefault(p, "botType", "BALANCED");
        Integer seat = (p != null && p.hasNonNull("seatIndex")) ? p.get("seatIndex").asInt() : null;
        Long buyIn = (p != null && p.hasNonNull("buyIn")) ? p.get("buyIn").asLong() : null;
        room.addBot(botType, seat, buyIn);
        broadcastLobby();
    }

    private void handleRemoveBot(JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        if (!"CASH".equals(room.mode())) {
            throw new IllegalStateException("Cannot remove bots from a tournament table");
        }
        int seatIndex = (int) longOrDefault(p, "seatIndex", -1);
        room.removeBotBySeat(seatIndex);
        broadcastLobby();
    }

    private void handleStartHand(JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        room.startHandManual();
    }

    private void handlePlayerAction(PlayerSessionManager.PlayerRecord player, JsonNode p) {
        TableRoom room = requireTable(text(p, "tableId"));
        String actionStr = text(p, "action");
        if (actionStr == null) {
            throw new IllegalArgumentException("Missing action type");
        }
        ActionType actionType = ActionType.valueOf(actionStr.toUpperCase());
        long amount = longOrDefault(p, "amount", 0);
        room.applyPlayerAction(player.playerId(), actionType, amount);
    }

    private void handleGetHandHistory(WebSocketSession session, String reqId, JsonNode p) {
        String tableId = text(p, "tableId");
        int limit = (int) longOrDefault(p, "limit", 25);
        List<HandHistoryDtos.HandSummary> summaries = handHistoryStore.findRecentSummaries(tableId, limit);
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("HAND_HISTORY", reqId, summaries));
    }

    private void handleGetHandReplay(WebSocketSession session, String reqId, JsonNode p) {
        String tableId = text(p, "tableId");
        long handNumber = longOrDefault(p, "handNumber", 0);
        var replay = handHistoryStore.findReplay(tableId, handNumber)
                .orElseThrow(() -> new IllegalArgumentException("Replay not found for hand #" + handNumber));
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("HAND_REPLAY", reqId, replay));
    }

    private void handleCreateTournament(WebSocketSession session, PlayerSessionManager.PlayerRecord player, String reqId, JsonNode p) {
        String name = textOrDefault(p, "name", "Sit & Go Championship");
        String type = textOrDefault(p, "type", "SNG");
        int maxPlayers = (int) longOrDefault(p, "maxPlayers", "MTT".equalsIgnoreCase(type) ? 12 : 6);
        int perTable = (int) longOrDefault(p, "playersPerTable", 6);
        long startingStack = longOrDefault(p, "startingStack", 1500);
        String speed = textOrDefault(p, "blindSpeed", "TURBO");
        int botFillCount = (int) longOrDefault(p, "botFillCount", 0);
        String botType = textOrDefault(p, "botType", "MIXED");

        TournamentRoom room = createTournamentInternal(name, type, maxPlayers, perTable, startingStack, speed, botFillCount, botType);
        broadcastLobby();
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("TOURNAMENT_UPDATE", reqId, room.toSummary()));
    }

    private void handleJoinTournament(WebSocketSession session, PlayerSessionManager.PlayerRecord player, String reqId, JsonNode p) {
        TournamentRoom room = requireTournament(text(p, "tournamentId"));
        room.registerHuman(player.playerId(), player.displayName());
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("TOURNAMENT_UPDATE", reqId, room.toSummary()));
        String tid = room.firstTableIdFor(player.playerId());
        if (tid != null) {
            tableRepository.findById(tid).ifPresent(t -> t.sendStateTo(player.playerId()));
        }
        broadcastLobby();
    }

    private void handleLeaveTournament(PlayerSessionManager.PlayerRecord player, JsonNode p) {
        TournamentRoom room = requireTournament(text(p, "tournamentId"));
        room.unregisterHuman(player.playerId());
        broadcastLobby();
    }

    private void handleFillTournamentBots(JsonNode p) {
        TournamentRoom room = requireTournament(text(p, "tournamentId"));
        int count = (int) longOrDefault(p, "count", 2);
        String botType = textOrDefault(p, "botType", "MIXED");
        room.fillWithBots(count, botType);
        broadcastLobby();
    }

    private void handleStartTournament(JsonNode p) {
        TournamentRoom room = requireTournament(text(p, "tournamentId"));
        room.start();
        broadcastLobby();
    }

    private TableRoom createCashTableInternal(String name, long sb, long bb, long stack, int maxSeats, boolean autoStart) {
        String id = "tbl-" + UUID.randomUUID().toString().substring(0, 8);
        TableConfig cfg = TableConfig.cashGame(id, Math.max(2, Math.min(9, maxSeats)), sb, bb, stack);
        TableRoom room = new TableRoom(
                name, "CASH", null, cfg, autoStart,
                sessionManager, handHistoryStore, scheduler,
                r -> broadcastLobbyThrottled(),
                null,
                null,
                () -> TableRoom.TournamentClockInfo.NONE
        );
        tableRepository.save(room);
        return room;
    }

    private TournamentRoom createTournamentInternal(String name, String type, int maxPlayers, int perTable, long startingStack, String speed, int botFillCount, String botType) {
        String id = "trn-" + UUID.randomUUID().toString().substring(0, 8);
        TournamentRoom room = new TournamentRoom(
                id, name, type, maxPlayers, perTable, startingStack, speed,
                sessionManager, tableRepository, handHistoryStore, scheduler,
                r -> broadcastLobbyThrottled()
        );
        if (botFillCount > 0) {
            room.fillWithBots(botFillCount, botType);
        }
        tournamentRepository.save(room);
        return room;
    }

    private LobbyDtos.LobbySnapshot buildLobbySnapshot() {
        List<LobbyDtos.TableSummary> cashTables = tableRepository.findAll().stream()
                .filter(t -> "CASH".equals(t.mode()))
                .map(TableRoom::toSummary)
                .sorted(Comparator.comparing(LobbyDtos.TableSummary::name))
                .toList();

        List<LobbyDtos.TournamentSummary> tournaments = tournamentRepository.findAll().stream()
                .map(TournamentRoom::toSummary)
                .sorted(Comparator.comparing(LobbyDtos.TournamentSummary::name))
                .toList();

        return new LobbyDtos.LobbySnapshot(cashTables, tournaments, BotRegistry.catalog(), sessionManager.onlineCount());
    }

    private void broadcastLobby() {
        lastLobbyBroadcastMs.set(System.currentTimeMillis());
        sessionManager.broadcastAll(WsEnvelope.OutboundMessage.of("LOBBY_UPDATE", buildLobbySnapshot()));
    }

    private void broadcastLobbyThrottled() {
        long now = System.currentTimeMillis();
        long prev = lastLobbyBroadcastMs.get();
        if (now - prev >= 450 && lastLobbyBroadcastMs.compareAndSet(prev, now)) {
            sessionManager.broadcastAll(WsEnvelope.OutboundMessage.of("LOBBY_UPDATE", buildLobbySnapshot()));
        }
    }

    private TableRoom requireTable(String tableId) {
        if (tableId == null || tableId.isBlank()) {
            throw new IllegalArgumentException("Missing tableId");
        }
        return tableRepository.findById(tableId)
                .orElseThrow(() -> new IllegalArgumentException("Table not found: " + tableId));
    }

    private TournamentRoom requireTournament(String tournamentId) {
        if (tournamentId == null || tournamentId.isBlank()) {
            throw new IllegalArgumentException("Missing tournamentId");
        }
        return tournamentRepository.findById(tournamentId)
                .orElseThrow(() -> new IllegalArgumentException("Tournament not found: " + tournamentId));
    }

    private void sendError(WebSocketSession session, String requestId, String code, String message) {
        sessionManager.sendToSession(session, WsEnvelope.OutboundMessage.reply("ERROR", requestId, new WsEnvelope.ErrorPayload(code, message)));
    }

    private static String text(JsonNode node, String field) {
        return (node != null && node.hasNonNull(field)) ? node.get(field).asText() : null;
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        String val = text(node, field);
        return (val == null || val.isBlank()) ? fallback : val;
    }

    private static long longOrDefault(JsonNode node, String field, long fallback) {
        return (node != null && node.hasNonNull(field) && node.get(field).canConvertToLong())
                ? node.get(field).asLong()
                : fallback;
    }

    private static boolean boolOrDefault(JsonNode node, String field, boolean fallback) {
        return (node != null && node.hasNonNull(field)) ? node.get(field).asBoolean() : fallback;
    }
}
