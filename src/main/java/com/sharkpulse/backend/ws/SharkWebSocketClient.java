package com.sharkpulse.backend.ws;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.sharkpulse.backend.service.TriggerEvaluationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.*;

@Slf4j
//@Component
@RequiredArgsConstructor
public class SharkWebSocketClient implements WebSocket.Listener {

    private final TriggerEvaluationService evaluationService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final StringBuilder messageBuffer = new StringBuilder();

    @Value("${shark.ws-url}")
    private String wsUrl;

    //@EventListener(ApplicationReadyEvent.class)
    public void connect() {
        log.info("Connecting to Shark Exchange WebSocket: {}", wsUrl);
        HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create(wsUrl), this)
                .exceptionally(ex -> {
                    log.error("Shark WS connection failed: {}", ex.getMessage());
                    scheduleReconnect();
                    return null;
                });
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        log.info("✅ Connected to Shark Exchange Public WebSocket");
        // Verify exact subscription format in docs.sharkexchange.in (Public Web Sockets)
        String subscribeFrame = """
                {
                  "method": "SUBSCRIBE",
                  "params": ["btcusdt@ticker", "xauusdt@ticker"],
                  "id": 1
                }
                """;
        webSocket.sendText(subscribeFrame, true);
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        messageBuffer.append(data);
        if (last) {
            handlePayload(messageBuffer.toString());
            messageBuffer.setLength(0);
        }
        webSocket.request(1);
        return null;
    }

    private void handlePayload(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            // Log raw frames initially if needed to confirm field names ("s" = symbol, "c" or "p" = price)
            if (node.has("s") && (node.has("c") || node.has("p"))) {
                String symbol = node.get("s").asText();
                String priceStr = node.has("c") ? node.get("c").asText() : node.get("p").asText();
                BigDecimal livePrice = new BigDecimal(priceStr);

                log.info("Tick -> {} : {}", symbol, livePrice);
                evaluationService.evaluateTick(symbol, livePrice);
            } else {
                log.info("WS Control/Other Frame: {}", json);
            }
        } catch (Exception e) {
            log.warn("Failed to parse WS payload: {}", json);
        }
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        log.warn("Shark WS closed ({}): {}. Reconnecting in 3s...", statusCode, reason);
        scheduleReconnect();
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        log.error("Shark WS error: {}", error.getMessage());
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        scheduler.schedule(this::connect, 3, TimeUnit.SECONDS);
    }
}