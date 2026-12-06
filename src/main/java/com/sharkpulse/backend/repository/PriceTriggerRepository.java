package com.sharkpulse.backend.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.sharkpulse.backend.model.PriceTrigger;
import com.sharkpulse.backend.model.PriceTrigger.TriggerStatus;

public interface PriceTriggerRepository extends JpaRepository<PriceTrigger, UUID> {
    List<PriceTrigger> findByStatus(TriggerStatus status);
    List<PriceTrigger> findAllByOrderByCreatedAtDesc();
    List<PriceTrigger> findByStatusAndTelegramChatId(TriggerStatus status, String telegramChatId);
    List<PriceTrigger> findByTelegramChatIdOrderByCreatedAtDesc(String telegramChatId);
}