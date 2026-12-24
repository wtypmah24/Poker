package io.pokerplatform.arena.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Serves classpath static web assets under a configured base directory with path-traversal protection.
 */
public final class StaticAssetHandler implements HttpHandler {
    private final String baseResourceDir;

    public StaticAssetHandler(String baseResourceDir) {
        this.baseResourceDir = baseResourceDir;
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        if (HttpSupport.handleCorsPreflight(ex)) {
            return;
        }
        String path = ex.getRequestURI().getPath();
        if ("/".equals(path) || path.isBlank()) {
            path = "/index.html";
        }
        if (path.contains("..")) {
            HttpSupport.sendBytes(ex, 403, "text/plain", "Forbidden".getBytes(StandardCharsets.UTF_8));
            return;
        }

        String resourcePath = baseResourceDir + path;
        try (InputStream is = StaticAssetHandler.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                HttpSupport.sendBytes(ex, 404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8));
                return;
            }
            HttpSupport.sendBytes(ex, 200, contentType(path), is.readAllBytes());
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=UTF-8";
        if (path.endsWith(".css")) return "text/css; charset=UTF-8";
        if (path.endsWith(".js")) return "application/javascript; charset=UTF-8";
        if (path.endsWith(".json")) return "application/json; charset=UTF-8";
        return "application/octet-stream";
    }
}