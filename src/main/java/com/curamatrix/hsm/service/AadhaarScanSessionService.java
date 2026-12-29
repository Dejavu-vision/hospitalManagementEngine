package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.response.AadhaarExtractedData;
import com.curamatrix.hsm.dto.response.AadhaarScanSessionResponse;
import com.curamatrix.hsm.repository.TenantRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ephemeral, single-use, hospital-isolated in-memory session store for Mobile-to-Desktop
 * Aadhaar scanning.
 *
 * STRICT PRIVACY:
 *  - No database persistence of Aadhaar data, QR payloads, or images.
 *  - Short 3-minute TTL with automatic purge every 30 seconds.
 *  - Immediate memory wipe on consume or cancel.
 *  - Cryptographically random 256-bit URL-safe session tokens.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AadhaarScanSessionService {

    private static final Duration SESSION_TTL = Duration.ofMinutes(3);
    private static final int MAX_ACTIVE_SESSIONS = 500;

    private final TenantRepository tenantRepository;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, ScanSession> sessions = new ConcurrentHashMap<>();

    public static class ScanSession {
        final String token;
        final Long tenantId;
        final String createdBy;
        final String hospitalName;
        final Instant expiresAt;
        final boolean consentRecorded;
        volatile String status; // WAITING_MOBILE | PROCESSING | READY | CONSUMED | EXPIRED | FAILED
        volatile AadhaarExtractedData extractedData;
        volatile String errorMessage;

        ScanSession(String token, Long tenantId, String createdBy, String hospitalName, Instant expiresAt, boolean consentRecorded) {
            this.token = token;
            this.tenantId = tenantId;
            this.createdBy = createdBy;
            this.hospitalName = hospitalName;
            this.expiresAt = expiresAt;
            this.consentRecorded = consentRecorded;
            this.status = "WAITING_MOBILE";
        }

        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }

        void clearSensitive() {
            this.extractedData = null;
            this.errorMessage = null;
        }
    }

    public AadhaarScanSessionResponse createSession(Long tenantId, String createdBy, boolean consentGiven) {
        if (!consentGiven) {
            throw new IllegalArgumentException("Explicit patient consent is required before Aadhaar scanning.");
        }
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required.");
        }
        purgeExpired();
        if (sessions.size() >= MAX_ACTIVE_SESSIONS) {
            throw new IllegalStateException("Too many active scan sessions. Please wait a moment and retry.");
        }

        byte[] tokenBytes = new byte[32];
        secureRandom.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);

        String hospitalName = tenantRepository.findById(tenantId)
                .map(t -> t.getHospitalName() != null ? t.getHospitalName() : "Hospital")
                .orElse("Hospital");

        ScanSession session = new ScanSession(token, tenantId, createdBy, hospitalName, Instant.now().plus(SESSION_TTL), true);
        sessions.put(token, session);

        // Log only non-PII operational metadata
        log.info("Aadhaar scan session created: tenantId={}, ttlSec={}", tenantId, SESSION_TTL.toSeconds());

        return AadhaarScanSessionResponse.builder()
                .token(token)
                .status(session.status)
                .expiresAt(session.expiresAt)
                .hospitalName(hospitalName)
                .consentRecorded(true)
                .build();
    }

    /** Public status check used by the mobile capture page (never returns extracted PII). */
    public AadhaarScanSessionResponse getPublicStatus(String token) {
        ScanSession session = requireActiveSession(token);
        return AadhaarScanSessionResponse.builder()
                .token(session.token)
                .status(session.status)
                .expiresAt(session.expiresAt)
                .hospitalName(session.hospitalName)
                .consentRecorded(session.consentRecorded)
                .build();
    }

    /** Authenticated desktop poll (validates tenant & creator isolation). */
    public AadhaarScanSessionResponse getDesktopStatus(String token, Long tenantId, String username) {
        ScanSession session = requireOwnedSession(token, tenantId, username);
        return AadhaarScanSessionResponse.builder()
                .token(session.token)
                .status(session.status)
                .expiresAt(session.expiresAt)
                .hospitalName(session.hospitalName)
                .consentRecorded(session.consentRecorded)
                .errorMessage(session.errorMessage)
                .build();
    }

    /** Single-use consume by authenticated desktop: returns extracted data ONCE and immediately wipes memory. */
    public AadhaarScanSessionResponse consumeDesktopResult(String token, Long tenantId, String username) {
        ScanSession session = requireOwnedSession(token, tenantId, username);
        synchronized (session) {
            if (!"READY".equals(session.status) || session.extractedData == null) {
                throw new IllegalStateException("Scan result is not ready yet (status=" + session.status + ").");
            }
            AadhaarExtractedData data = session.extractedData;
            session.status = "CONSUMED";
            session.clearSensitive();
            sessions.remove(token);
            log.info("Aadhaar scan session consumed & wiped: tenantId={}", tenantId);
            return AadhaarScanSessionResponse.builder()
                    .token(token)
                    .status("CONSUMED")
                    .expiresAt(session.expiresAt)
                    .hospitalName(session.hospitalName)
                    .consentRecorded(true)
                    .extractedData(data)
                    .build();
        }
    }

    /** Marks session READY with extracted data (called by mobile capture endpoints). */
    public void completeSession(String token, AadhaarExtractedData data) {
        ScanSession session = requireActiveSession(token);
        synchronized (session) {
            if (!"WAITING_MOBILE".equals(session.status) && !"PROCESSING".equals(session.status)) {
                throw new IllegalStateException("This scan session has already been used or closed.");
            }
            session.extractedData = data;
            session.errorMessage = null;
            session.status = "READY";
            log.info("Aadhaar scan session ready: tenantId={}, source={}, status={}",
                    session.tenantId, data.getSource(), data.getVerificationStatus());
        }
    }

    public void markProcessing(String token) {
        ScanSession session = requireActiveSession(token);
        synchronized (session) {
            if (!"WAITING_MOBILE".equals(session.status)) {
                throw new IllegalStateException("This scan session is no longer accepting submissions.");
            }
            session.status = "PROCESSING";
        }
    }

    public void markFailed(String token, String message) {
        ScanSession session = sessions.get(token);
        if (session == null || session.isExpired()) return;
        synchronized (session) {
            if ("CONSUMED".equals(session.status)) return;
            session.extractedData = null;
            session.errorMessage = message;
            // Revert to WAITING_MOBILE so the mobile user can retry within TTL if desired
            session.status = "WAITING_MOBILE";
        }
    }

    public void cancelSession(String token, Long tenantId, String username) {
        ScanSession session = sessions.get(token);
        if (session == null) return;
        if (!tenantId.equals(session.tenantId) || (session.createdBy != null && !session.createdBy.equals(username))) {
            throw new SecurityException("Access denied for this scan session.");
        }
        synchronized (session) {
            session.clearSensitive();
            sessions.remove(token);
        }
    }

    private ScanSession requireActiveSession(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Invalid session token.");
        }
        ScanSession session = sessions.get(token);
        if (session == null) {
            throw new IllegalStateException("Session expired or invalid. Please generate a new QR code on desktop.");
        }
        if (session.isExpired()) {
            session.clearSensitive();
            sessions.remove(token);
            throw new IllegalStateException("Session expired. Please generate a new QR code on desktop.");
        }
        return session;
    }

    private ScanSession requireOwnedSession(String token, Long tenantId, String username) {
        ScanSession session = requireActiveSession(token);
        if (!tenantId.equals(session.tenantId)) {
            throw new SecurityException("Cross-hospital access denied for this scan session.");
        }
        if (session.createdBy != null && username != null && !session.createdBy.equals(username)) {
            throw new SecurityException("This scan session belongs to another user.");
        }
        return session;
    }

    @Scheduled(fixedDelay = 30_000L)
    public void purgeExpired() {
        sessions.entrySet().removeIf(entry -> {
            ScanSession s = entry.getValue();
            if (s.isExpired() || "CONSUMED".equals(s.status)) {
                s.clearSensitive();
                return true;
            }
            return false;
        });
    }
}
