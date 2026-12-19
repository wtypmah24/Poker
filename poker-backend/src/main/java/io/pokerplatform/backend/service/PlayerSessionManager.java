package io.pokerplatform.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.pokerplatform.backend.dto.WsEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Tracks connected human players, WebSocket sessions, and reconnection tokens.
 */
@Service
public class PlayerSessionManager {
    private static final Logger log = LoggerFactory.getLogger(PlayerSessionManager.class);

    public static final class PlayerRecord {
        private final String playerId;
        private final String sessionToken;
        private volatile String displayName;
        private volatile String wsSessionId;
        private volatile boolean online;
        private volatile String activeTableId;
        private volatile String activeTournamentId;

        PlayerRecord(String playerId, String sessionToken, String displayName) {
            this.playerId = playerId;
            this.sessionToken = sessionToken;
            this.displayName = displayName;
        }

        public String playerId() { return playerId; }
        public String sessionToken() { return sessionToken; }
        public String displayName() { return displayName; }
        public void setDisplayName(String displayName) { this.displayName = displayName; }
        public String wsSessionId() { return wsSessionId; }
        public boolean isOnline() { return online; }
        public String activeTableId() { return activeTableId; }
        public void setActiveTableId(String activeTableId) { this.activeTableId = activeTableId; }
        public String activeTournamentId() { return activeTournamentId; }
        public void setActiveTournamentId(String activeTournamentId) { this.activeTournamentId = activeTournamentId; }
    }

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, PlayerRecord> playersById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, WebSocketSession> sessionsByWsId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> playerIdByWsId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> sendLocks = new ConcurrentHashMap<>();

    public PlayerSessionManager(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void registerSocket(WebSocketSession session) {
        sessionsByWsId.put(session.getId(), session);
        sendLocks.put(session.getId(), new Object());
    }

    public PlayerRecord connectOrReconnect(WebSocketSession session, String requestedPlayerId, String requestedToken, String displayName) {
        String safeName = sanitizeName(displayName);
        PlayerRecord record = null;

        if (requestedPlayerId != null && !requestedPlayerId.isBlank() && requestedToken != null && !requestedToken.isBlank()) {
            PlayerRecord existing = playersById.get(requestedPlayerId);
            if (existing != null && existing.sessionToken().equals(requestedToken)) {
                record = existing;
                if (safeName != null) {
                    record.setDisplayName(safeName);
                }
            }
        }

        if (record == null) {
            String newId = "p-" + UUID.randomUUID().toString().substring(0, 8);
            String token = UUID.randomUUID().toString().replace("-", "");
            record = new PlayerRecord(newId, token, safeName != null ? safeName : "Guest " + newId.substring(2, 6).toUpperCase());
            playersById.put(newId, record);
        }

        // Detach previous socket if reconnecting from a new connection
        String oldWsId = record.wsSessionId;
        if (oldWsId != null && !oldWsId.equals(session.getId())) {
            playerIdByWsId.remove(oldWsId);
        }

        record.wsSessionId = session.getId();
        record.online = true;
        playerIdByWsId.put(session.getId(), record.playerId);
        return record;
    }

    public PlayerRecord markDisconnected(String wsSessionId) {
        sessionsByWsId.remove(wsSessionId);
        sendLocks.remove(wsSessionId);
        String playerId = playerIdByWsId.remove(wsSessionId);
        if (playerId == null) {
            return null;
        }
        PlayerRecord record = playersById.get(playerId);
        if (record != null && wsSessionId.equals(record.wsSessionId)) {
            record.online = false;
            record.wsSessionId = null;
        }
        return record;
    }

    public PlayerRecord getByWsSession(String wsSessionId) {
        String pid = playerIdByWsId.get(wsSessionId);
        return pid == null ? null : playersById.get(pid);
    }

    public PlayerRecord getByPlayerId(String playerId) {
        return playerId == null ? null : playersById.get(playerId);
    }

    public Set<String> onlinePlayerIds() {
        return playersById.values().stream()
                .filter(PlayerRecord::isOnline)
                .map(PlayerRecord::playerId)
                .collect(Collectors.toSet());
    }

    public int onlineCount() {
        return (int) playersById.values().stream().filter(PlayerRecord::isOnline).count();
    }

    public void sendToPlayer(String playerId, WsEnvelope.OutboundMessage message) {
        PlayerRecord record = playersById.get(playerId);
        if (record == null || record.wsSessionId == null) {
            return;
        }
        sendToWsId(record.wsSessionId, message);
    }

    public void sendToSession(WebSocketSession session, WsEnvelope.OutboundMessage message) {
        if (session == null) {
            return;
        }
        sendToWsId(session.getId(), message);
    }

    public void sendToWsId(String wsSessionId, WsEnvelope.OutboundMessage message) {
        WebSocketSession session = sessionsByWsId.get(wsSessionId);
        if (session == null || !session.isOpen()) {
            return;
        }
        Object lock = sendLocks.computeIfAbsent(wsSessionId, k -> new Object());
        try {
            String json = objectMapper.writeValueAsString(message);
            synchronized (lock) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException e) {
            log.debug("Failed sending message to ws {}: {}", wsSessionId, e.getMessage());
        }
    }

    public void broadcastAll(WsEnvelope.OutboundMessage message) {
        try {
            String json = objectMapper.writeValueAsString(message);
            Collection<WebSocketSession> snapshot = sessionsByWsId.values();
            for (WebSocketSession session : snapshot) {
                if (!session.isOpen()) {
                    continue;
                }
                Object lock = sendLocks.get(session.getId());
                if (lock == null) {
                    continue;
                }
                synchronized (lock) {
                    if (session.isOpen()) {
                        try {
                            session.sendMessage(new TextMessage(json));
                        } catch (IOException e) {
                            log.debug("Broadcast skip ws {}: {}", session.getId(), e.getMessage());
                        }
                    }
                }
            }
        } catch (IOException e) {
            log.warn("Failed serializing broadcast message: {}", e.getMessage());
        }
    }

    private static String sanitizeName(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().replaceAll("\\s+", " ");
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 24 ? trimmed.substring(0, 24) : trimmed;
    }
}
