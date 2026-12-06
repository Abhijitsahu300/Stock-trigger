package com.sharkpulse.backend.service;

import com.sharkpulse.backend.model.PriceTrigger;
import com.sharkpulse.backend.model.PriceTrigger.TriggerStatus;
import com.sharkpulse.backend.repository.PriceTriggerRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
public class TelegramBotCommandService {

    private static final BigDecimal DEFAULT_BUFFER_PERCENT = new BigDecimal("0.25");

    private final PriceTriggerRepository triggerRepository;
    private final TriggerEvaluationService evaluationService;
    private final RestClient restClient;
    private final String botToken;
    private final String allowedChatId;
    private final String defaultPhone;

    private long lastUpdateId = 0;

    public TelegramBotCommandService(
            PriceTriggerRepository triggerRepository,
            TriggerEvaluationService evaluationService,
            @Value("${alerts.telegram.bot-token:}") String botToken,
            @Value("${alerts.telegram.chat-id:}") String allowedChatId,
            @Value("${alerts.telegram.default-phone:+919876543210}") String defaultPhone) {
        this.triggerRepository = triggerRepository;
        this.evaluationService = evaluationService;
        this.restClient = RestClient.create();
        this.botToken = botToken;
        this.allowedChatId = allowedChatId;
        this.defaultPhone = defaultPhone;
    }

    @Scheduled(fixedDelay = 1500)
    public void pollCommands() {
        if (botToken.isBlank() || allowedChatId.isBlank()) {
            return;
        }

        try {
            long offset = lastUpdateId > 0 ? lastUpdateId + 1 : 0;
            JsonNode root = restClient.get()
                    .uri("https://api.telegram.org/bot{token}/getUpdates?offset={offset}&timeout=0",
                            botToken, offset)
                    .retrieve()
                    .body(JsonNode.class);

            if (root == null || !root.path("ok").asBoolean(false)) {
                return;
            }

            JsonNode results = root.get("result");
            if (results == null || !results.isArray()) {
                return;
            }

            for (JsonNode update : results) {
                long updateId = update.path("update_id").asLong(0);
                if (updateId > lastUpdateId) {
                    lastUpdateId = updateId;
                }

                JsonNode message = update.get("message");
                if (message == null || !message.has("text")) {
                    continue;
                }

                String chatId = message.path("chat").path("id").asText("");
                if (!allowedChatId.equals(chatId)) {
                    log.warn("Ignored Telegram command from unauthorized chatId: {}", chatId);
                    continue;
                }

                String text = message.get("text").asText("").trim();
                handleCommand(chatId, text);
            }
        } catch (Exception e) {
            log.debug("Telegram command polling error: {}", e.getMessage());
        }
    }

    private void handleCommand(String chatId, String text) {
        if (text.isEmpty()) {
            return;
        }

        String[] parts = text.split("\\s+");
        String cmd = parts[0].toLowerCase();

        switch (cmd) {
            case "/start", "/help" -> sendHelp(chatId);
            case "/set" -> handleSet(chatId, parts);
            case "/list" -> handleList(chatId);
            case "/delete" -> handleDelete(chatId, parts);
            default -> {
                if (cmd.startsWith("/")) {
                    sendReply(chatId, "Unknown command. Send /help to see available commands.");
                }
            }
        }
    }

    private void handleSet(String chatId, String[] parts) {
        if (parts.length < 3 || parts.length > 5) {
            sendReply(chatId, "Usage: /set <SYMBOL> <TARGET_PRICE> [BUFFER_PERCENT] [CHANNELS]\nExample: /set BTCUSDT 59700 0.5 CALL,TELEGRAM");
            return;
        }

        try {
            String symbol = parts[1].trim().toUpperCase();
            BigDecimal targetPrice = new BigDecimal(parts[2]);
            BigDecimal bufferPercent = parts.length >= 4
                    ? new BigDecimal(parts[3])
                    : DEFAULT_BUFFER_PERCENT;
            String channels = parts.length == 5
                    ? parts[4].trim().toUpperCase()
                    : "TELEGRAM";

            if (targetPrice.compareTo(BigDecimal.ZERO) <= 0 || bufferPercent.compareTo(BigDecimal.ZERO) < 0) {
                sendReply(chatId, "Target price must be > 0 and buffer % must be >= 0.");
                return;
            }

            PriceTrigger trigger = PriceTrigger.builder()
                    .symbol(symbol)
                    .targetPrice(targetPrice)
                    .bufferPercent(bufferPercent)
                    .phoneNumber(defaultPhone)
                    .channels(channels)
                    .status(TriggerStatus.ACTIVE)
                    .build();

            PriceTrigger saved = triggerRepository.save(trigger);
            evaluationService.addToCache(saved);

            String shortId = saved.getId().toString().substring(0, 8);
            sendReply(chatId, String.format(
                    "✅ Trigger Set!\nID: %s\nSymbol: %s\nTarget: %s (±%s%%)\nChannels: %s\nStatus: ACTIVE",
                    shortId, saved.getSymbol(),
                    saved.getTargetPrice().toPlainString(),
                    saved.getBufferPercent().toPlainString(),
                    saved.getChannels()
            ));
        } catch (NumberFormatException e) {
            sendReply(chatId, "Invalid number format. Example: /set BTCUSDT 59700 0.25 CALL,TELEGRAM");
        }
    }

    private void handleList(String chatId) {
        List<PriceTrigger> active = triggerRepository.findByStatus(TriggerStatus.ACTIVE);
        if (active.isEmpty()) {
            sendReply(chatId, "No active triggers right now.");
            return;
        }

        StringBuilder sb = new StringBuilder("📋 Active Triggers:\n");
        for (PriceTrigger t : active) {
            String shortId = t.getId().toString().substring(0, 8);
            sb.append(String.format("• [%s] %s @ %s (±%s%%)\n",
                    shortId, t.getSymbol(),
                    t.getTargetPrice().toPlainString(),
                    t.getBufferPercent().toPlainString()));
        }
        sendReply(chatId, sb.toString().trim());
    }

    private void handleDelete(String chatId, String[] parts) {
        if (parts.length != 2) {
            sendReply(chatId, "Usage: /delete <ID_OR_PREFIX>\nExample: /delete a1b2c3d4");
            return;
        }

        String prefix = parts[1].trim().toLowerCase();
        Optional<PriceTrigger> match = triggerRepository.findAllByOrderByCreatedAtDesc().stream()
                .filter(t -> t.getId().toString().toLowerCase().startsWith(prefix))
                .findFirst();

        if (match.isEmpty()) {
            sendReply(chatId, "No trigger found matching: " + prefix);
            return;
        }

        PriceTrigger target = match.get();
        evaluationService.removeFromCache(target.getId(), target.getSymbol());
        triggerRepository.delete(target);

        sendReply(chatId, String.format("🗑️ Deleted trigger [%s] (%s @ %s)",
                target.getId().toString().substring(0, 8),
                target.getSymbol(),
                target.getTargetPrice().toPlainString()));
    }

    private void sendHelp(String chatId) {
        sendReply(chatId, """
                🤖 SharkPulse Bot Commands:
                /set <SYMBOL> <PRICE> [BUFFER%] [CHANNELS] — Create an alert (e.g. /set BTCUSDT 59700 0.5 CALL,TELEGRAM)
                /list — List active triggers
                /delete <ID> — Delete a trigger by ID or prefix
                /help — Show this message""");
    }

    private void sendReply(String chatId, String text) {
        try {
            restClient.post()
                    .uri("https://api.telegram.org/bot{token}/sendMessage", botToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "chat_id", chatId,
                            "text", text
                    ))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("Failed to send Telegram reply: {}", e.getMessage());
        }
    }
}
