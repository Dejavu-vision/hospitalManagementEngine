package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.response.AadhaarExtractedData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Unverified OCR fallback for scanned/uploaded Aadhaar card images using CuraMatrix's existing
 * PlatformAiKeyService (Gemini Vision / OpenAI Vision).
 *
 * STRICT PRIVACY & HONESTY:
 *  - Instructs the vision model to NEVER extract or return the 12-digit Aadhaar number or VID.
 *  - Redacts any accidental 12-digit sequence defensively before returning.
 *  - Always labels output UNVERIFIED_OCR (signatureVerified=false).
 *  - Never returns mock data: if no vision key is configured, throws IllegalStateException
 *    with code OCR_NOT_CONFIGURED.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AadhaarOcrService {

    private static final Set<String> ALLOWED_MIME = Set.of("image/jpeg", "image/jpg", "image/png", "image/webp");
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024; // 5 MB
    private static final Pattern TWELVE_DIGITS = Pattern.compile("\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b");

    private static final String EXTRACTION_PROMPT = """
            You are extracting ONLY basic patient registration demographics from an Indian ID card image for a hospital front desk.
            Return strictly valid JSON with ONLY these keys (no markdown fences, no commentary):
            {
              "fullName": string or "",
              "dateOfBirth": "YYYY-MM-DD" or "",
              "yearOfBirth": integer or null,
              "gender": "MALE" | "FEMALE" | "OTHER" | "",
              "guardianName": string or "",
              "address": string or ""
            }
            CRITICAL PRIVACY RULES:
            - NEVER extract, output, or reference the 12-digit Aadhaar number, VID, enrolment number, or QR code data.
            - NEVER invent missing fields; leave them empty string "" or null.
            - Strip leading "S/O", "D/O", "W/O", "C/O" prefix from guardianName.
            - Convert DD/MM/YYYY or DD-MM-YYYY to YYYY-MM-DD. If only a birth year is printed, set dateOfBirth to "" and yearOfBirth to the year integer.
            """;

    private final PlatformAiKeyService aiKeyService;
    private final ObjectMapper objectMapper;

    /**
     * Disabled by default so no Aadhaar card image ever leaves the server to an external AI API
     * unless explicitly enabled by deployment configuration (AADHAAR_OCR_EXTERNAL_ENABLED=true).
     */
    @Value("${aadhaar.ocr.external-enabled:false}")
    private boolean externalOcrEnabled;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public boolean isExternalOcrEnabled() {
        return externalOcrEnabled;
    }

    public boolean isOcrConfigured() {
        if (!externalOcrEnabled) return false;
        return !safe(aiKeyService.getGeminiApiKey()).isEmpty()
                || !safe(aiKeyService.getOpenaiApiKey()).isEmpty();
    }

    public AadhaarExtractedData extractFromImage(byte[] imageBytes, String contentType) {
        if (!externalOcrEnabled) {
            throw new IllegalStateException("OCR_DISABLED: External cloud OCR is disabled by security policy so Aadhaar images never leave the server. Please scan the Aadhaar Secure QR code (processed 100% locally) or enter details manually.");
        }
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("Image file is empty.");
        }
        if (imageBytes.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Image exceeds maximum allowed size of 5 MB.");
        }
        String mime = (contentType == null ? "image/jpeg" : contentType.trim().toLowerCase());
        if ("image/jpg".equals(mime)) mime = "image/jpeg";
        if (!ALLOWED_MIME.contains(mime)) {
            throw new IllegalArgumentException("Unsupported image type. Please upload JPEG, PNG, or WEBP.");
        }

        String provider = safe(aiKeyService.getProvider()).toUpperCase();
        String geminiKey = safe(aiKeyService.getGeminiApiKey());
        String openaiKey = safe(aiKeyService.getOpenaiApiKey());

        if (geminiKey.isEmpty() && openaiKey.isEmpty()) {
            throw new IllegalStateException("OCR_NOT_CONFIGURED: No Gemini or OpenAI Vision API key is configured in Super Admin AI Settings. Please scan the Aadhaar Secure QR code or enter patient details manually.");
        }

        String base64 = Base64.getEncoder().encodeToString(imageBytes);
        String rawJson;
        if (("OPENAI".equals(provider) && !openaiKey.isEmpty()) || geminiKey.isEmpty()) {
            rawJson = callOpenAiVision(base64, mime, openaiKey, safe(aiKeyService.getOpenaiModel()).isEmpty() ? "gpt-4o-mini" : aiKeyService.getOpenaiModel().trim());
        } else {
            rawJson = callGeminiVision(base64, mime, geminiKey, safe(aiKeyService.getGeminiModel()).isEmpty() ? "gemini-2.0-flash" : aiKeyService.getGeminiModel().trim());
        }

        return parseOcrJson(rawJson);
    }

    private String callGeminiVision(String base64, String mime, String apiKey, String model) {
        try {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + apiKey;
            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of(
                            "parts", List.of(
                                    Map.of("text", EXTRACTION_PROMPT),
                                    Map.of("inline_data", Map.of("mime_type", mime, "data", base64))
                            )
                    )),
                    "generationConfig", Map.of("temperature", 0.0, "responseMimeType", "application/json")
            );
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                log.warn("Gemini OCR returned HTTP {}", res.statusCode());
                throw new IllegalStateException("OCR service failed (HTTP " + res.statusCode() + ").");
            }
            JsonNode root = objectMapper.readTree(res.body());
            return root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Gemini Vision OCR error: {}", e.getMessage());
            throw new IllegalStateException("OCR processing failed. Please retry or enter details manually.");
        }
    }

    private String callOpenAiVision(String base64, String mime, String apiKey, String model) {
        try {
            String dataUrl = "data:" + mime + ";base64," + base64;
            Map<String, Object> body = Map.of(
                    "model", model,
                    "temperature", 0.0,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(Map.of(
                            "role", "user",
                            "content", List.of(
                                    Map.of("type", "text", "text", EXTRACTION_PROMPT),
                                    Map.of("type", "image_url", "image_url", Map.of("url", dataUrl))
                            )
                    ))
            );
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.openai.com/v1/chat/completions"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                log.warn("OpenAI OCR returned HTTP {}", res.statusCode());
                throw new IllegalStateException("OCR service failed (HTTP " + res.statusCode() + ").");
            }
            JsonNode root = objectMapper.readTree(res.body());
            return root.path("choices").path(0).path("message").path("content").asText("");
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            log.warn("OpenAI Vision OCR error: {}", e.getMessage());
            throw new IllegalStateException("OCR processing failed. Please retry or enter details manually.");
        }
    }

    private AadhaarExtractedData parseOcrJson(String rawText) {
        try {
            String cleaned = safe(rawText)
                    .replaceFirst("^```(?:json)?\\s*", "")
                    .replaceFirst("\\s*```$", "")
                    .trim();
            JsonNode node = objectMapper.readTree(cleaned);

            String fullName = redactDigits(node.path("fullName").asText(""));
            String dob = node.path("dateOfBirth").asText("").trim();
            Integer yob = node.hasNonNull("yearOfBirth") && node.path("yearOfBirth").isInt()
                    ? node.path("yearOfBirth").asInt()
                    : null;
            if (!dob.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
                dob = null;
            }
            String genderRaw = node.path("gender").asText("").trim().toUpperCase();
            String gender = ("MALE".equals(genderRaw) || "FEMALE".equals(genderRaw) || "OTHER".equals(genderRaw))
                    ? genderRaw : "";
            String guardian = redactDigits(node.path("guardianName").asText(""));
            String address = redactDigits(node.path("address").asText(""));

            String[] parts = AadhaarExtractedData.splitName(fullName);

            return AadhaarExtractedData.builder()
                    .fullName(fullName)
                    .firstName(parts[0])
                    .lastName(parts[1])
                    .dateOfBirth(dob)
                    .yearOfBirth(yob)
                    .gender(gender)
                    .guardianName(guardian)
                    .address(address)
                    .verificationStatus("UNVERIFIED_OCR")
                    .signatureVerified(false)
                    .source("OCR")
                    .warningMessage("Extracted via OCR (UNVERIFIED). OCR cannot confirm Aadhaar authenticity — carefully verify every field against the physical card before registering.")
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException("Could not interpret OCR response. Please retry with a clearer photo or enter details manually.");
        }
    }

    /** Defensively removes any accidental 12-digit Aadhaar-like sequence from returned text. */
    private String redactDigits(String input) {
        if (input == null || input.isBlank()) return "";
        return TWELVE_DIGITS.matcher(input).replaceAll("").replaceAll("\\s{2,}", " ").trim();
    }

    private String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
