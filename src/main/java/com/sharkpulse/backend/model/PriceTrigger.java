package com.sharkpulse.backend.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "price_trigger", indexes = {
        @Index(name = "idx_symbol_status", columnList = "symbol, status")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PriceTrigger {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 20)
    private String symbol; // e.g., BTCUSDT, XAUUSDT

    @Column(nullable = false, precision = 18, scale = 8)
    private BigDecimal targetPrice;

    @Column(nullable = false, precision = 6, scale = 3)
    private BigDecimal bufferPercent; // e.g., 0.25 means ±0.25% around targetPrice

    @Column(nullable = false, length = 20)
    private String phoneNumber; // e.g., +919876543210

    @Column(nullable = false, length = 50)
    private String channels; // e.g., "CALL,TELEGRAM"

    @Column(length = 50)
    private String telegramChatId; // Per-user Telegram chat ID (falls back to default if null)

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private TriggerStatus status = TriggerStatus.ACTIVE;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    private Instant triggeredAt;

    /**
     * Checks if livePrice is within [targetPrice - tolerance, targetPrice + tolerance].
     */
    public boolean isWithinRange(BigDecimal livePrice) {
        if (livePrice == null || targetPrice == null || bufferPercent == null) {
            return false;
        }
        BigDecimal tolerance = targetPrice.multiply(bufferPercent)
                .divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP);
        BigDecimal difference = livePrice.subtract(targetPrice).abs();
        return difference.compareTo(tolerance) <= 0;
    }

    public enum TriggerStatus {
        ACTIVE,
        TRIGGERED,
        PAUSED
    }
}