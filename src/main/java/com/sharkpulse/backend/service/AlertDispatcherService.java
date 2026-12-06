package com.sharkpulse.backend.service;

import com.sharkpulse.backend.model.PriceTrigger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
public class AlertDispatcherService {

    private final RestClient restClient;
    private final String telegramBotToken;
    private final String telegramChatId;
    private final String twilioAccountSid;
    private final String twilioAuthToken;
    private final String twilioFromNumber;
    private final String callMeBotUser;

    public AlertDispatcherService(
            @Value("${alerts.telegram.bot-token:}") String telegramBotToken,
            @Value("${alerts.telegram.chat-id:}") String telegramChatId,
            @Value("${alerts.twilio.account-sid:}") String twilioAccountSid,
            @Value("${alerts.twilio.auth-token:}") String twilioAuthToken,
            @Value("${alerts.twilio.from-number:}") String twilioFromNumber,
            @Value("${alerts.callmebot.username:}") String callMeBotUser) {
        this.restClient = RestClient.create();
        this.telegramBotToken = telegramBotToken;
        this.telegramChatId = telegramChatId;
        this.twilioAccountSid = twilioAccountSid;
        this.twilioAuthToken = twilioAuthToken;
        this.twilioFromNumber = twilioFromNumber;
        this.callMeBotUser = callMeBotUser;
    }

    @Async
    public void dispatch(PriceTrigger trigger, BigDecimal livePrice) {
        if (trigger.getChannels() == null || trigger.getChannels().isBlank()) {
            return;
        }

        Set<String> channels = Arrays.stream(trigger.getChannels().split(","))
                .map(String::trim)
                .map(String::toUpperCase)
                .collect(Collectors.toSet());

        if (channels.contains("TELEGRAM")) {
            sendTelegramAlert(trigger, livePrice);
        }

        if (channels.contains("TG_CALL") || channels.contains("CALLMEBOT")) {
            initiateCallMeBotCall(trigger, livePrice);
        }

        if (channels.contains("CALL")) {
            if (!twilioAccountSid.isBlank() && !twilioAuthToken.isBlank() && !twilioFromNumber.isBlank()) {
                initiateTwilioCall(trigger, livePrice);
            } else if (!callMeBotUser.isBlank()) {
                initiateCallMeBotCall(trigger, livePrice);
            } else {
                log.warn("Neither Twilio nor CallMeBot configured; skipping voice call for trigger {}", trigger.getId());
            }
        }
    }

    private void sendTelegramAlert(PriceTrigger trigger, BigDecimal livePrice) {
        String targetChatId = (trigger.getTelegramChatId() != null && !trigger.getTelegramChatId().isBlank())
                ? trigger.getTelegramChatId()
                : telegramChatId;

        if (telegramBotToken.isBlank() || targetChatId.isBlank()) {
            log.warn("Telegram credentials not configured; skipping Telegram alert for trigger {}", trigger.getId());
            return;
        }

        String text = String.format(
                "🚨 SharkPulse Alert!\nSymbol: %s\nLive Price: %s\nTarget Price: %s (±%s%%)",
                trigger.getSymbol(),
                livePrice.toPlainString(),
                trigger.getTargetPrice().toPlainString(),
                trigger.getBufferPercent().toPlainString()
        );

        try {
            restClient.post()
                    .uri("https://api.telegram.org/bot{token}/sendMessage", telegramBotToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "chat_id", targetChatId,
                            "text", text
                    ))
                    .retrieve()
                    .toBodilessEntity();
            log.info("Sent Telegram alert for {} (trigger {})", trigger.getSymbol(), trigger.getId());
        } catch (Exception e) {
            log.error("Failed to send Telegram alert for trigger {}: {}", trigger.getId(), e.getMessage());
        }
    }

    private void initiateTwilioCall(PriceTrigger trigger, BigDecimal livePrice) {
        if (twilioAccountSid.isBlank() || twilioAuthToken.isBlank() || twilioFromNumber.isBlank()) {
            log.warn("Twilio credentials not configured; skipping voice call for trigger {}", trigger.getId());
            return;
        }
        if (trigger.getPhoneNumber() == null || trigger.getPhoneNumber().isBlank()) {
            log.warn("No phone number on trigger {}; skipping voice call", trigger.getId());
            return;
        }

        String twiml = String.format(
                "<Response><Say>SharkPulse alert! %s has reached %s, near your target price of %s.</Say></Response>",
                trigger.getSymbol(),
                livePrice.toPlainString(),
                trigger.getTargetPrice().toPlainString()
        );

        MultiValueMap<String, String> formData = new LinkedMultiValueMap<>();
        formData.add("To", trigger.getPhoneNumber());
        formData.add("From", twilioFromNumber);
        formData.add("Twiml", twiml);

        try {
            restClient.post()
                    .uri("https://api.twilio.com/2010-04-01/Accounts/{sid}/Calls.json", twilioAccountSid)
                    .headers(headers -> headers.setBasicAuth(twilioAccountSid, twilioAuthToken))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(formData)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Initiated Twilio call to {} for {} (trigger {})",
                    trigger.getPhoneNumber(), trigger.getSymbol(), trigger.getId());
        } catch (Exception e) {
            log.error("Failed to initiate Twilio call for trigger {}: {}", trigger.getId(), e.getMessage());
        }
    }

    private void initiateCallMeBotCall(PriceTrigger trigger, BigDecimal livePrice) {
        if (callMeBotUser.isBlank()) {
            log.warn("CallMeBot username not configured; skipping Telegram voice call for trigger {}", trigger.getId());
            return;
        }

        String spokenText = String.format(
                "SharkPulse alert! %s has reached %s, near your target price of %s.",
                trigger.getSymbol(),
                livePrice.toPlainString(),
                trigger.getTargetPrice().toPlainString()
        );

        try {
            String encodedText = URLEncoder.encode(spokenText, StandardCharsets.UTF_8);
            URI uri = URI.create(String.format(
                    "https://api.callmebot.com/start.php?user=%s&text=%s&lang=en-US-Standard-C&rpt=2",
                    callMeBotUser, encodedText));
            restClient.get()
                    .uri(uri)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Initiated CallMeBot Telegram voice call to {} for {} (trigger {})",
                    callMeBotUser, trigger.getSymbol(), trigger.getId());
        } catch (Exception e) {
            log.error("Failed to initiate CallMeBot call for trigger {}: {}", trigger.getId(), e.getMessage());
        }
    }
}
