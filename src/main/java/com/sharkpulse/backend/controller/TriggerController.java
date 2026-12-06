package com.sharkpulse.backend.controller;

import com.sharkpulse.backend.model.PriceTrigger;
import com.sharkpulse.backend.model.PriceTrigger.TriggerStatus;
import com.sharkpulse.backend.repository.PriceTriggerRepository;
import com.sharkpulse.backend.service.TriggerEvaluationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/triggers")
@CrossOrigin(origins = "${app.cors.allowed-origins:http://localhost:5173}")
@RequiredArgsConstructor
public class TriggerController {

    private final PriceTriggerRepository triggerRepository;
    private final TriggerEvaluationService evaluationService;

    @GetMapping
    public List<PriceTrigger> getAllTriggers() {
        return triggerRepository.findAllByOrderByCreatedAtDesc();
    }

    @PostMapping
    public ResponseEntity<PriceTrigger> createTrigger(@RequestBody PriceTrigger request) {
        request.setId(null);
        request.setSymbol(request.getSymbol().trim().toUpperCase());
        request.setStatus(TriggerStatus.ACTIVE);
        request.setTriggeredAt(null);

        PriceTrigger saved = triggerRepository.save(request);
        evaluationService.addToCache(saved);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @PatchMapping("/{id}/toggle")
    public ResponseEntity<PriceTrigger> toggleTrigger(@PathVariable UUID id) {
        return triggerRepository.findById(id)
                .map(trigger -> {
                    if (trigger.getStatus() == TriggerStatus.ACTIVE) {
                        trigger.setStatus(TriggerStatus.PAUSED);
                        PriceTrigger saved = triggerRepository.save(trigger);
                        evaluationService.removeFromCache(saved.getId(), saved.getSymbol());
                        return ResponseEntity.ok(saved);
                    } else if (trigger.getStatus() == TriggerStatus.PAUSED) {
                        trigger.setStatus(TriggerStatus.ACTIVE);
                        PriceTrigger saved = triggerRepository.save(trigger);
                        evaluationService.addToCache(saved);
                        return ResponseEntity.ok(saved);
                    } else {
                        return ResponseEntity.badRequest().<PriceTrigger>build();
                    }
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteTrigger(@PathVariable UUID id) {
        return triggerRepository.findById(id)
                .map(trigger -> {
                    evaluationService.removeFromCache(trigger.getId(), trigger.getSymbol());
                    triggerRepository.delete(trigger);
                    return ResponseEntity.noContent().<Void>build();
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
