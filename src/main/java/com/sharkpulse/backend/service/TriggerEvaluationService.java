package com.sharkpulse.backend.service;

import com.sharkpulse.backend.model.PriceTrigger;
import com.sharkpulse.backend.model.PriceTrigger.TriggerStatus;
import com.sharkpulse.backend.repository.PriceTriggerRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Service
@RequiredArgsConstructor
public class TriggerEvaluationService {

    private final PriceTriggerRepository triggerRepository;
    private final AlertDispatcherService alertDispatcher;

    // Maps SYMBOL (e.g. "BTCUSDT") -> thread-safe list of ACTIVE triggers
    private final Map<String, List<PriceTrigger>> activeCache = new ConcurrentHashMap<>();

    @PostConstruct
    public void loadActiveTriggers() {
        activeCache.clear();
        triggerRepository.findByStatus(TriggerStatus.ACTIVE).forEach(this::addToCache);
        log.info("Loaded {} active symbol groups into trigger cache", activeCache.size());
    }

    public void addToCache(PriceTrigger trigger) {
        if (trigger.getStatus() != TriggerStatus.ACTIVE) return;
        activeCache.computeIfAbsent(trigger.getSymbol().toUpperCase(), k -> new CopyOnWriteArrayList<>())
                   .add(trigger);
    }

    public void removeFromCache(UUID triggerId, String symbol) {
        List<PriceTrigger> list = activeCache.get(symbol.toUpperCase());
        if (list != null) {
            list.removeIf(t -> t.getId().equals(triggerId));
        }
    }

    public void evaluateTick(String symbol, BigDecimal livePrice) {
        List<PriceTrigger> triggers = activeCache.get(symbol.toUpperCase());
        if (triggers == null || triggers.isEmpty()) {
            return;
        }

        for (PriceTrigger trigger : triggers) {
            if (trigger.isWithinRange(livePrice)) {
                // Remove from memory immediately so rapid ticks don't fire duplicate calls
                boolean removed = triggers.remove(trigger);
                if (!removed) continue;

                trigger.setStatus(TriggerStatus.TRIGGERED);
                trigger.setTriggeredAt(Instant.now());
                triggerRepository.save(trigger);

                log.info("🚨 TRIGGER FIRED! {} hit {} (Target: {} ±{}%) -> Notify {} via [{}]",
                        symbol, livePrice, trigger.getTargetPrice(),
                        trigger.getBufferPercent(), trigger.getPhoneNumber(), trigger.getChannels());

                alertDispatcher.dispatch(trigger, livePrice);
            }
        }
    }
}