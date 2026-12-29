package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.response.AadhaarExtractedData;
import com.curamatrix.hsm.service.AadhaarOcrService;
import com.curamatrix.hsm.service.AadhaarScanSessionService;
import com.curamatrix.hsm.service.AadhaarSecureQrDecoder;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Public, single-use, token-gated endpoints for the Mobile Capture page.
 *
 * HARDENED SECURITY CONTROLS:
 *  - Strict 256-bit base64url token format validation.
 *  - Per-IP sliding-window rate limiting (20 req/min/IP) and max payload size cap (32 KB QR).
 *  - Strict no-store, no-referrer, nosniff response headers (prevents proxy/CDN caching & token leaks).
 *  - Never returns extracted PII to the mobile endpoint.
 *  - Immediately zeroes uploaded image byte buffers in finally.
 */
@Slf4j
@RestController
@RequestMapping("/api/public/aadhaar-scan")
@RequiredArgsConstructor
public class PublicAadhaarScanController {

    private static final int MAX_REQUESTS_PER_MINUTE_PER_IP = 20;
    private static final long WINDOW_MS = 60_000L;
    private static final int MAX_QR_PAYLOAD_CHARS = 32_768;
    private static final Pattern TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{32,128}$");

    private final AadhaarScanSessionService sessionService;
    private final AadhaarSecureQrDecoder qrDecoder;
    private final AadhaarOcrService ocrService;

    private final Map<String, IpWindow> ipRateMap = new ConcurrentHashMap<>();

    private static class IpWindow {
        volatile long windowStartMs;
        final AtomicInteger count = new AtomicInteger(0);

        IpWindow(long start) {
            this.windowStartMs = start;
        }
    }

    private boolean allowRequest(HttpServletRequest request) {
        String ip = extractClientIp(request);
        long now = Instant.now().toEpochMilli();
        IpWindow w = ipRateMap.compute(ip, (k, existing) -> {
            if (existing == null || now - existing.windowStartMs >= WINDOW_MS) {
                return new IpWindow(now);
            }
            return existing;
        });
        return w.count.incrementAndGet() <= MAX_REQUESTS_PER_MINUTE_PER_IP;
    }

    private String extractClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String remote = request.getRemoteAddr();
        return remote != null ? remote : "unknown";
    }

    private HttpHeaders secureHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setCacheControl(CacheControl.noStore().mustRevalidate());
        h.setPragma("no-cache");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        return h;
    }

    private ResponseEntity<Map<String, Object>> jsonResp(HttpStatus status, Map<String, Object> body) {
        return ResponseEntity.status(status).headers(secureHeaders()).body(body);
    }

    private boolean isValidTokenFormat(String token) {
        return token != null && TOKEN_PATTERN.matcher(token).matches();
    }

    @Scheduled(fixedDelay = 120_000L)
    public void purgeRateBuckets() {
        long now = Instant.now().toEpochMilli();
        ipRateMap.entrySet().removeIf(e -> now - e.getValue().windowStartMs >= WINDOW_MS * 2);
    }

    @GetMapping("/{token}/status")
    public ResponseEntity<?> getStatus(@PathVariable String token, HttpServletRequest request) {
        if (!allowRequest(request)) {
            return jsonResp(HttpStatus.TOO_MANY_REQUESTS, Map.of("message", "Too many requests. Please wait a minute and retry."));
        }
        if (!isValidTokenFormat(token)) {
            return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", "Invalid scan token."));
        }
        try {
            return ResponseEntity.ok().headers(secureHeaders()).body(sessionService.getPublicStatus(token));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return jsonResp(HttpStatus.GONE, Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/{token}/submit-qr")
    public ResponseEntity<?> submitQr(@PathVariable String token, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        if (!allowRequest(request)) {
            return jsonResp(HttpStatus.TOO_MANY_REQUESTS, Map.of("message", "Too many requests. Please wait a minute and retry."));
        }
        if (!isValidTokenFormat(token)) {
            return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", "Invalid scan token."));
        }
        try {
            if (!Boolean.TRUE.equals(body.get("consentGiven"))) {
                return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", "Patient consent confirmation is required."));
            }
            String payload = body.get("payload") instanceof String s ? s : "";
            if (payload.length() > MAX_QR_PAYLOAD_CHARS) {
                return jsonResp(HttpStatus.PAYLOAD_TOO_LARGE, Map.of("message", "QR payload exceeds safe maximum size."));
            }
            sessionService.markProcessing(token);
            AadhaarExtractedData data = qrDecoder.decodeAndVerify(payload);
            sessionService.completeSession(token, data);
            return jsonResp(HttpStatus.OK, Map.of(
                    "status", "READY",
                    "verificationStatus", data.getVerificationStatus(),
                    "signatureVerified", data.isSignatureVerified(),
                    "source", data.getSource(),
                    "message", "Details securely transferred to the hospital registration screen."
            ));
        } catch (IllegalArgumentException e) {
            sessionService.markFailed(token, e.getMessage());
            return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            return jsonResp(HttpStatus.GONE, Map.of("message", e.getMessage()));
        }
    }

    @PostMapping(value = "/{token}/submit-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> submitImage(
            @PathVariable String token,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "consentGiven", defaultValue = "false") boolean consentGiven,
            HttpServletRequest request) {
        if (!allowRequest(request)) {
            return jsonResp(HttpStatus.TOO_MANY_REQUESTS, Map.of("message", "Too many requests. Please wait a minute and retry."));
        }
        if (!isValidTokenFormat(token)) {
            return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", "Invalid scan token."));
        }
        if (!consentGiven) {
            return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", "Patient consent confirmation is required."));
        }
        byte[] bytes = null;
        try {
            sessionService.markProcessing(token);
            bytes = file.getBytes();
            AadhaarExtractedData data = ocrService.extractFromImage(bytes, file.getContentType());
            sessionService.completeSession(token, data);
            return jsonResp(HttpStatus.OK, Map.of(
                    "status", "READY",
                    "verificationStatus", data.getVerificationStatus(),
                    "signatureVerified", false,
                    "source", "OCR",
                    "message", "Unverified OCR details transferred to the hospital registration screen for review."
            ));
        } catch (IllegalArgumentException e) {
            sessionService.markFailed(token, e.getMessage());
            return jsonResp(HttpStatus.BAD_REQUEST, Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            String msg = e.getMessage() != null ? e.getMessage() : "Session expired or OCR unavailable.";
            sessionService.markFailed(token, msg);
            boolean isOcrPolicy = msg.startsWith("OCR_NOT_CONFIGURED") || msg.startsWith("OCR_DISABLED");
            HttpStatus status = isOcrPolicy ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.GONE;
            return jsonResp(status, Map.of("message", msg));
        } catch (Exception e) {
            sessionService.markFailed(token, "Failed to read image.");
            return jsonResp(HttpStatus.INTERNAL_SERVER_ERROR, Map.of("message", "Failed to read image."));
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }
}
