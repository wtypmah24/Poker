package io.pokerplatform.arena.web;

import com.sun.net.httpserver.HttpExchange;
import io.pokerplatform.arena.json.MiniJson;
import io.pokerplatform.arena.model.BotTypeInfo;
import io.pokerplatform.arena.model.BotView;
import io.pokerplatform.arena.repository.BotRepository;
import io.pokerplatform.bots.BotRegistry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * REST endpoints for bot archetypes and the arena bot pool (`/api/bot-types`, `/api/bots`).
 */
public final class BotController {
    private final BotRepository botRepository;

    public BotController(BotRepository botRepository) {
        this.botRepository = botRepository;
    }

    public void handleBotTypes(HttpExchange ex) throws IOException {
        HttpSupport.handle(ex, () -> {
            List<BotTypeInfo> list = new ArrayList<>();
            for (BotRegistry.BotDescriptor d : BotRegistry.catalog()) {
                list.add(new BotTypeInfo(d.type(), d.label(), d.style(), d.description()));
            }
            list.add(new BotTypeInfo(
                    "CUSTOM",
                    "Custom Tuned Bot",
                    "CUSTOM",
                    "Configurable bot with tunable tightness, aggression, and bluff frequency."
            ));
            HttpSupport.sendJson(ex, 200, list);
        });
    }

    public void handleBots(HttpExchange ex) throws IOException {
        HttpSupport.handle(ex, () -> {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();

            if ("/api/bots".equals(path)) {
                if ("GET".equals(method)) {
                    HttpSupport.sendJson(ex, 200, botRepository.listAll());
                    return;
                }
                if ("POST".equals(method)) {
                    Map<String, Object> body = HttpSupport.readJsonBody(ex);
                    BotView created = botRepository.createBot(
                            MiniJson.str(body, "name", "Bot"),
                            MiniJson.str(body, "type", "BALANCED"),
                            MiniJson.lng(body, "bankroll", 10000),
                            MiniJson.dbl(body, "tightness", 0.50),
                            MiniJson.dbl(body, "aggression", 0.60),
                            MiniJson.dbl(body, "bluffFrequency", 0.15)
                    );
                    HttpSupport.sendJson(ex, 201, created);
                    return;
                }
            }

            if (path.startsWith("/api/bots/") && path.endsWith("/bankroll") && "POST".equals(method)) {
                String botId = path.substring("/api/bots/".length(), path.length() - "/bankroll".length());
                Map<String, Object> body = HttpSupport.readJsonBody(ex);
                long amount = MiniJson.lng(body, "amount", 0);
                HttpSupport.sendJson(ex, 200, botRepository.addBankroll(botId, amount));
                return;
            }

            if (path.startsWith("/api/bots/") && "DELETE".equals(method)) {
                String botId = path.substring("/api/bots/".length());
                if (botRepository.deleteById(botId)) {
                    HttpSupport.sendJson(ex, 200, Map.of("deleted", botId));
                } else {
                    HttpSupport.sendJson(ex, 404, Map.of("error", "Bot not found: " + botId));
                }
                return;
            }

            HttpSupport.sendJson(ex, 405, Map.of("error", "Method not allowed"));
        });
    }
}