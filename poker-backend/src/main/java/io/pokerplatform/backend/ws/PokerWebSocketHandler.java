package io.pokerplatform.backend.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.pokerplatform.backend.dto.WsEnvelope;
import io.pokerplatform.backend.service.PokerPlatformService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * WebSocket handler mounted at {@code /poker/ws} for all real-time gameplay and lobby messages.
 */
@Component
public class PokerWebSocketHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(PokerWebSocketHandler.class);

    private final ObjectMapper objectMapper;
    private final PokerPlatformService platformService;

    public PokerWebSocketHandler(ObjectMapper objectMapper, PokerPlatformService platformService) {
        this.objectMapper = objectMapper;
        this.platformService = platformService;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        platformService.handleSocketOpened(session);
        log.debug("WebSocket connected: {}", session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            WsEnvelope.InboundMessage inbound = objectMapper.readValue(message.getPayload(), WsEnvelope.InboundMessage.class);
            platformService.handleMessage(session, inbound);
        } catch (Exception e) {
            log.debug("Invalid WebSocket payload from {}: {}", session.getId(), e.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        platformService.handleSocketClosed(session);
        log.debug("WebSocket closed: {} ({})", session.getId(), status);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket transport error on {}: {}", session.getId(), exception.getMessage());
    }
}
