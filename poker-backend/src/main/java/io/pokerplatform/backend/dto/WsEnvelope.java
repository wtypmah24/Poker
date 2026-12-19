package io.pokerplatform.backend.dto;

import com.fasterxml.jackson.databind.JsonNode;

public final class WsEnvelope {
    private WsEnvelope() {
    }

    public record InboundMessage(String type, String requestId, JsonNode payload) {
    }

    public record OutboundMessage(String type, String requestId, Object payload) {
        public static OutboundMessage of(String type, Object payload) {
            return new OutboundMessage(type, null, payload);
        }

        public static OutboundMessage reply(String type, String requestId, Object payload) {
            return new OutboundMessage(type, requestId, payload);
        }
    }

    public record ErrorPayload(String code, String message) {
    }
}
