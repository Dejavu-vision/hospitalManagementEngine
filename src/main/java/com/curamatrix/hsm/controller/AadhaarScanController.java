package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.response.AadhaarExtractedData;
import com.curamatrix.hsm.dto.response.AadhaarScanSessionResponse;
import com.curamatrix.hsm.service.AadhaarOcrService;
import com.curamatrix.hsm.service.AadhaarScanSessionService;
import com.curamatrix.hsm.service.AadhaarSecureQrDecoder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authenticated desktop endpoints for Smart Aadhaar Document Scanning.
 * Scoped strictly to the logged-in user's hospital (TenantContext) and creator identity.
 */
@Slf4j
@RestController
@RequestMapping("/api/patients/aadhaar-scan")
@RequiredArgsConstructor
public class AadhaarScanController {

    private final AadhaarScanSessionService sessionService;
    private final AadhaarSecureQrDecoder qrDecoder;
    private final AadhaarOcrService ocrService;

    @GetMapping("/capabilities")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> getCapabilities() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("uidaiCertConfigured", qrDecoder.isCertificateConfigured());
        map.put("ocrConfigured", ocrService.isOcrConfigured());
        return ResponseEntity.ok(map);
    }

    @PostMapping("/sessions")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<?> createSession(@RequestBody Map<String, Object> body, Authentication auth) {
        try {
            boolean consentGiven = Boolean.TRUE.equals(body.get("consentGiven"));
            Long tenantId = TenantContext.getTenantId();
            String username = auth != null ? auth.getName() : null;
            AadhaarScanSessionResponse res = sessionService.createSession(tenantId, username, consentGiven);
            return ResponseEntity.status(HttpStatus.CREATED).body(res);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("message", e.getMessage()));
        }
    }

    @GetMapping("/sessions/{token}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<?> getSessionStatus(@PathVariable String token, Authentication auth) {
        try {
            Long tenantId = TenantContext.getTenantId();
            String username = auth != null ? auth.getName() : null;
            return ResponseEntity.ok(sessionService.getDesktopStatus(token, tenantId, username));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.GONE).body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/sessions/{token}/consume")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<?> consumeSession(@PathVariable String token, Authentication auth) {
        try {
            Long tenantId = TenantContext.getTenantId();
            String username = auth != null ? auth.getName() : null;
            return ResponseEntity.ok(sessionService.consumeDesktopResult(token, tenantId, username));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
        }
    }

    @DeleteMapping("/sessions/{token}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<Void> cancelSession(@PathVariable String token, Authentication auth) {
        try {
            sessionService.cancelSession(token, TenantContext.getTenantId(), auth != null ? auth.getName() : null);
        } catch (SecurityException ignored) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/extract-qr")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<?> extractQr(@RequestBody Map<String, Object> body) {
        try {
            if (!Boolean.TRUE.equals(body.get("consentGiven"))) {
                return ResponseEntity.badRequest().body(Map.of("message", "Patient consent is required before Aadhaar processing."));
            }
            String payload = body.get("payload") instanceof String s ? s : "";
            AadhaarExtractedData data = qrDecoder.decodeAndVerify(payload);
            return ResponseEntity.ok(data);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping(value = "/extract-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<?> extractImage(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "consentGiven", defaultValue = "false") boolean consentGiven) {
        if (!consentGiven) {
            return ResponseEntity.badRequest().body(Map.of("message", "Patient consent is required before Aadhaar processing."));
        }
        byte[] bytes = null;
        try {
            bytes = file.getBytes();
            AadhaarExtractedData data = ocrService.extractFromImage(bytes, file.getContentType());
            return ResponseEntity.ok(data);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            String msg = e.getMessage() != null ? e.getMessage() : "OCR processing failed.";
            HttpStatus status = msg.startsWith("OCR_NOT_CONFIGURED") ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            return ResponseEntity.status(status).body(Map.of("message", msg, "code", msg.startsWith("OCR_NOT_CONFIGURED") ? "OCR_NOT_CONFIGURED" : "OCR_ERROR"));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message", "Failed to read uploaded document."));
        } finally {
            // Immediately wipe uploaded image bytes from memory (zero disk/memory retention)
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }
}
