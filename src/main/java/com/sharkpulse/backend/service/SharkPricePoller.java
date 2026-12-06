package com.sharkpulse.backend.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;

@Slf4j
@Service
public class SharkPricePoller {

    private final TriggerEvaluationService evaluationService;
    private final RestClient restClient;

    // Verify exact symbol format on Shark Exchange (e.g., BTC-USDT vs BTCUSDT)
    private final List<String> watchedPairs = List.of("BTCUSDT", "XAUUSDT");

    public SharkPricePoller(
            TriggerEvaluationService evaluationService,
            @Value("${shark.rest-url}") String restUrl) {
        this.evaluationService = evaluationService;
        this.restClient = RestClient.builder().baseUrl(restUrl).build();
    }

    @Scheduled(fixedRate = 1000)
    public void fetchLivePrices() {
        for (String pair : watchedPairs) {
            try {
                JsonNode response = restClient.get()
                        .uri("/v1/market/ticker24Hr/{contractPair}", pair)
                        .retrieve()
                        .body(JsonNode.class);

                BigDecimal livePrice = extractLastPrice(response);
                if (livePrice != null) {
                    log.debug("Live Price -> {} : {}", pair, livePrice);
                    evaluationService.evaluateTick(pair, livePrice);
                } else {
                    log.info("Raw Ticker Response for {}: {}", pair, response);
                }
            } catch (Exception e) {
                log.error("Failed to fetch ticker for {}: {}", pair, e.getMessage());
            }
        }
    }

    private BigDecimal extractLastPrice(JsonNode root) {
        if (root == null) return null;
        JsonNode dataNode = root.has("data") ? root.get("data") : root;

        for (String key : List.of("lastPrice", "c", "price", "ltp", "close", "closePrice")) {
            if (dataNode.has(key) && !dataNode.get(key).isNull()) {
                return new BigDecimal(dataNode.get(key).asText());
            }
        }
        return null;
    }
}