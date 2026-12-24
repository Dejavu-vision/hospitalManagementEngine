package com.curamatrix.hsm.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages tenant-scoped SSE emitters for real-time queue update notifications.
 *
 * Broadcasts are decoupled from open DB transactions via ApplicationEventPublisher +
 * TransactionalEventListener(AFTER_COMMIT) + @Async("hsmAsyncExecutor") so clients
 * never read uncommitted state and slow network I/O never holds Hikari connections.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QueueEventService {

    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            log.warn("Failed to serialize SSE payload: {}", e.getMessage());
            return "{}";
        }
    }

    // Outer key: tenantId, Inner key: clientId (UUID from frontend)
    private final Map<Long, Map<String, SseEmitter>> emittersByTenant = new ConcurrentHashMap<>();

    public record SseBroadcastEvent(Long tenantId, String eventName, String payload) {}

    public SseEmitter register(Long tenantId, String clientId) {
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L);

        emitter.onCompletion(() -> removeEmitter(tenantId, clientId, "completion"));
        emitter.onTimeout(()   -> removeEmitter(tenantId, clientId, "timeout"));
        emitter.onError(ex     -> removeEmitter(tenantId, clientId, "error: " + (ex != null ? ex.getMessage() : "unknown")));

        emittersByTenant
                .computeIfAbsent(tenantId, k -> new ConcurrentHashMap<>())
                .put(clientId, emitter);

        log.debug("SSE client registered: tenant={}, client={} (tenant total: {})",
                tenantId, clientId, getConnectedClientCount(tenantId));

        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event()
                        .name("connected")
                        .data("{\"status\":\"connected\",\"clientId\":\"" + clientId + "\"}"));
            }
        } catch (Exception e) {
            removeEmitter(tenantId, clientId, "initial-send-failed");
        }

        return emitter;
    }

    public void broadcastQueueUpdate(Long tenantId, Long doctorId) {
        if (tenantId == null) return;
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("type", "QUEUE_UPDATED");
        body.put("doctorId", doctorId);
        body.put("tenantId", tenantId);
        body.put("timestamp", LocalDateTime.now().toString());
        eventPublisher.publishEvent(new SseBroadcastEvent(tenantId, "queue-update", toJson(body)));
    }

    public void broadcastDoctorCallRequest(Long tenantId, Long doctorId, Long appointmentId, String patientName) {
        if (tenantId == null) return;
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("type", "DOCTOR_CALL_REQUEST");
        body.put("doctorId", doctorId);
        body.put("appointmentId", appointmentId);
        body.put("patientName", patientName != null ? patientName : "");
        body.put("tenantId", tenantId);
        body.put("timestamp", LocalDateTime.now().toString());
        eventPublisher.publishEvent(new SseBroadcastEvent(tenantId, "queue-update", toJson(body)));
    }

    public void broadcastDiscountRequested(Long tenantId, Long patientId, String patientName, BigDecimal discount, Long targetAdminId) {
        if (tenantId == null) return;
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("type", "DISCOUNT_REQUESTED");
        body.put("patientId", patientId);
        body.put("patientName", patientName != null ? patientName : "");
        body.put("discount", discount);
        if (targetAdminId != null) body.put("targetAdminId", targetAdminId);
        body.put("tenantId", tenantId);
        body.put("timestamp", LocalDateTime.now().toString());
        eventPublisher.publishEvent(new SseBroadcastEvent(tenantId, "queue-update", toJson(body)));
    }

    public void broadcastDiscountResponded(Long tenantId, Long patientId, String patientName, Boolean approved, String feedback) {
        if (tenantId == null) return;
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("type", "DISCOUNT_RESPONDED");
        body.put("patientId", patientId);
        body.put("patientName", patientName != null ? patientName : "");
        body.put("approved", approved);
        if (feedback != null) body.put("feedback", feedback);
        body.put("tenantId", tenantId);
        body.put("timestamp", LocalDateTime.now().toString());
        eventPublisher.publishEvent(new SseBroadcastEvent(tenantId, "queue-update", toJson(body)));
    }

    void deliverNow(Long tenantId, String eventName, String payload) {
        Map<String, SseEmitter> tenantEmitters = emittersByTenant.get(tenantId);
        if (tenantEmitters == null || tenantEmitters.isEmpty()) {
            return;
        }

        List<String> staleClients = new ArrayList<>();
        tenantEmitters.forEach((clientId, emitter) -> {
            try {
                synchronized (emitter) {
                    emitter.send(SseEmitter.event().name(eventName).data(payload));
                }
            } catch (Exception ex) {
                staleClients.add(clientId);
                log.debug("Removed stale SSE emitter: tenant={}, client={}, reason={}",
                        tenantId, clientId, ex.getMessage());
            }
        });

        staleClients.forEach(tenantEmitters::remove);
        if (tenantEmitters.isEmpty()) {
            emittersByTenant.remove(tenantId, tenantEmitters);
        }
    }

    @Scheduled(fixedDelay = 25000)
    public void sendHeartbeat() {
        if (emittersByTenant.isEmpty()) return;

        String payload = "{\"ts\":" + System.currentTimeMillis() + "}";
        List<Long> tenantKeys = new ArrayList<>(emittersByTenant.keySet());
        for (Long tenantId : tenantKeys) {
            deliverNow(tenantId, "heartbeat", payload);
        }
    }

    public int getConnectedClientCount(Long tenantId) {
        Map<String, SseEmitter> tenantEmitters = emittersByTenant.get(tenantId);
        return tenantEmitters == null ? 0 : tenantEmitters.size();
    }

    private void removeEmitter(Long tenantId, String clientId, String reason) {
        Map<String, SseEmitter> tenantEmitters = emittersByTenant.get(tenantId);
        if (tenantEmitters != null) {
            tenantEmitters.remove(clientId);
            if (tenantEmitters.isEmpty()) {
                emittersByTenant.remove(tenantId, tenantEmitters);
            }
            log.debug("SSE client removed ({}): tenant={}, client={}", reason, tenantId, clientId);
        }
    }

    @Component
    @RequiredArgsConstructor
    static class AfterCommitSseListener {
        private final QueueEventService queueEventService;

        @Async("hsmAsyncExecutor")
        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
        public void onBroadcastEvent(SseBroadcastEvent event) {
            queueEventService.deliverNow(event.tenantId(), event.eventName(), event.payload());
        }
    }
}
