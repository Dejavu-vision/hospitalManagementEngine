package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.response.AadhaarExtractedData;
import com.curamatrix.hsm.service.AadhaarOcrService;
import com.curamatrix.hsm.service.AadhaarScanSessionService;
import com.curamatrix.hsm.service.AadhaarSecureQrDecoder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Arrays;
import java.util.Map;

/**
 * Public, single-use, token-gated endpoints for the Mobile Capture page.
 * Security relies strictly on the 256-bit ephemeral session token (3-min TTL, single-use).
 * Never returns extracted PII to the mobile endpoint beyond the immediate acknowledgement status.
 */
@Slf4j
@RestController
@RequestMapping("/api/public/aadhaar-scan")
@RequiredArgsConstructor
public class PublicAadhaarScanController {

    private final AadhaarScanSessionService sessionService;
    private final AadhaarSecureQrDecoder qrDecoder;
    private final AadhaarOcrService ocrService;

    @GetMapping("/{token}/status")
    public ResponseEntity<?> getStatus(@PathVariable String token) {
        try {
            return ResponseEntity.ok(sessionService.getPublicStatus(token));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.GONE).body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/{token}/submit-qr")
    public ResponseEntity<?> submitQr(@PathVariable String token, @RequestBody Map<String, Object> body) {
        try {
            if (!Boolean.TRUE.equals(body.get("consentGiven"))) {
                return ResponseEntity.badRequest().body(Map.of("message", "Patient consent confirmation is required."));
            }
            sessionService.markProcessing(token);
            String payload = body.get("payload") instanceof String s ? s : "";
            AadhaarExtractedData data = qrDecoder.decodeAndVerify(payload);
            sessionService.completeSession(token, data);
            return ResponseEntity.ok(Map.of(
                    "status", "READY",
                    "verificationStatus", data.getVerificationStatus(),
                    "signatureVerified", data.isSignatureVerified(),
                    "source", data.getSource(),
                    "message", "Details securely transferred to the hospital registration screen."
            ));
        } catch (IllegalArgumentException e) {
            sessionService.markFailed(token, e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.GONE).body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping(value = "/{token}/submit-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> submitImage(
            @PathVariable String token,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "consentGiven", defaultValue = "false") boolean consentGiven) {
        if (!consentGiven) {
            return ResponseEntity.badRequest().body(Map.of("message", "Patient consent confirmation is required."));
        }
        byte[] bytes = null;
        try {
            sessionService.markProcessing(token);
            bytes = file.getBytes();
            AadhaarExtractedData data = ocrService.extractFromImage(bytes, file.getContentType());
            sessionService.completeSession(token, data);
            return ResponseEntity.ok(Map.of(
                    "status", "READY",
                    "verificationStatus", data.getVerificationStatus(),
                    "signatureVerified", false,
                    "source", "OCR",
                    "message", "Unverified OCR details transferred to the hospital registration screen for review."
            ));
        } catch (IllegalArgumentException e) {
            sessionService.markFailed(token, e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            String msg = e.getMessage() != null ? e.getMessage() : "Session expired or OCR unavailable.";
            sessionService.markFailed(token, msg);
            HttpStatus status = msg.startsWith("OCR_NOT_CONFIGURED") ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.GONE;
            return ResponseEntity.status(status).body(Map.of("message", msg));
        } catch (Exception e) {
            sessionService.markFailed(token, "Failed to read image.");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message", "Failed to read image."));
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }
}
