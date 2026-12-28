package io.pokerplatform.backend.config;

import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.Map;

/**
 * Health check endpoint and SPA fallback routes so deep-links serve index.html from the same origin.
 */
@Controller
public class SpaController {

    @GetMapping({"/api/health", "/poker/api/health"})
    @ResponseBody
    public ResponseEntity<Map<String, Object>> health() {
        return ResponseEntity.ok(Map.of("status", "UP", "service", "texas-holdem-poker"));
    }

    @GetMapping({"/lobby", "/table/{id}", "/tournament/{id}", "/arena", "/poker", "/poker/"})
    public String forwardToSpa() {
        return "forward:/index.html";
    }
}
