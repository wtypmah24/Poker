package io.pokerplatform.arena.web;

import com.sun.net.httpserver.HttpExchange;
import io.pokerplatform.arena.json.MiniJson;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Shared HTTP utilities for CORS handling, JSON serialization, request body reading, and error mapping.
 */
public final class HttpSupport {
    private HttpSupport() {
    }

    @FunctionalInterface
    public interface ExchangeAction {
        void execute() throws Exception;
    }

    public static void handle(HttpExchange ex, ExchangeAction action) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        try {
            action.execute();
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage() == null ? "Invalid request" : e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            sendJson(ex, 500, Map.of("error", e.getMessage() == null ? "Internal server error" : e.getMessage()));
        }
    }

    public static boolean handleCorsPreflight(HttpExchange ex) throws IOException {
        addCorsHeaders(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    public static String readBody(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    public static Map<String, Object> readJsonBody(HttpExchange ex) throws IOException {
        return MiniJson.parseObject(readBody(ex));
    }

    public static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = MiniJson.toJson(payload).getBytes(StandardCharsets.UTF_8);
        sendBytes(ex, status, "application/json; charset=UTF-8", bytes);
    }

    public static void sendBytes(HttpExchange ex, int status, String contentType, byte[] bytes) throws IOException {
        addCorsHeaders(ex);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void addCorsHeaders(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }
}