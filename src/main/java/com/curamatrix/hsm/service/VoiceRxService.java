package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.response.VoiceRxResponse;
import com.curamatrix.hsm.dto.response.VoiceRxResponse.VoiceRxMedicineItem;
import com.curamatrix.hsm.entity.Medicine;
import com.curamatrix.hsm.repository.MedicineRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Multilingual AI Voice Prescription parser (English, Hindi, Kannada, Hinglish,
 * Kanglish).
 * Reuses PlatformAiKeyService (Gemini native audio or OpenAI Whisper + Chat
 * Completions)
 * and matches extracted medicines against the tenant's active Medicine
 * Catalogue.
 *
 * IMPORTANT: External AI HTTP calls run outside database transactions to avoid
 * holding
 * Hikari pool connections.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VoiceRxService {

    private static final long MAX_AUDIO_BYTES = 10L * 1024 * 1024; // 10 MB
    private static final int MATCH_THRESHOLD = 85;
    private static final Set<String> VALID_FORMS = Set.of(
            "TABLET", "CAPSULE", "SYRUP", "CREAM", "OINTMENT", "GEL", "SERUM", "DROPS", "INHALER", "INJECTION");
    private static final Set<String> VALID_TIMINGS = Set.of("AF", "BF", "WF", "Local");
    private static final Pattern CLEAN_PATTERN = Pattern.compile("[*`.,()\\[\\]{}:;!?/\\\\_-]+");
    private static final Pattern FORM_WORD_PATTERN = Pattern.compile(
            "\\b(tab|tablet|tablets|cap|capsule|capsules|syp|syrup|inj|injection|drops|drop|cream|oint|ointment|gel|inh|inhaler|respule)\\b",
            Pattern.CASE_INSENSITIVE);

    private final PlatformAiKeyService aiKeyService;
    private final MedicineRepository medicineRepository;
    private final ObjectMapper objectMapper;

    @Value("${ai.template.openai.base-url:https://api.openai.com/v1}")
    private String openaiBaseUrl;

    @Value("${ai.template.timeout-seconds:45}")
    private int timeoutSeconds;

    public static class AiNotConfiguredException extends RuntimeException {
        public AiNotConfiguredException(String message) {
            super(message);
        }
    }

    public VoiceRxResponse parseVoiceRx(MultipartFile audioFile, String languageHint) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required.");
        }
        if (audioFile == null || audioFile.isEmpty()) {
            throw new IllegalArgumentException("Audio recording is empty. Please speak and try again.");
        }
        if (audioFile.getSize() > MAX_AUDIO_BYTES) {
            throw new IllegalArgumentException("Audio recording exceeds 10 MB limit. Please keep it shorter.");
        }

        byte[] audioBytes;
        try {
            audioBytes = audioFile.getBytes();
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not read uploaded audio recording.");
        }

        String mimeType = normalizeMimeType(audioFile.getContentType(), audioFile.getOriginalFilename());
        String fileExt = extensionForMime(mimeType);
        String hint = (languageHint != null && !languageHint.isBlank()) ? languageHint.trim() : "en-hi-kn";

        String provider = safeUpper(aiKeyService.getProvider(), "AUTO");
        String geminiKey = safeTrim(aiKeyService.getGeminiApiKey());
        String openaiKey = safeTrim(aiKeyService.getOpenaiApiKey());

        boolean hasGemini = !geminiKey.isEmpty();
        boolean hasOpenai = !openaiKey.isEmpty();

        if (!hasGemini && !hasOpenai) {
            throw new AiNotConfiguredException(
                    "AI voice service is not configured yet. Please configure a Gemini or OpenAI API key in Super Admin AI Settings.");
        }

        AiResult aiResult = null;
        Exception lastError = null;

        boolean tryGeminiFirst = "GEMINI".equals(provider) || ("AUTO".equals(provider) && hasGemini);
        boolean tryOpenaiFirst = "OPENAI".equals(provider) || ("AUTO".equals(provider) && !hasGemini && hasOpenai);

        if (tryGeminiFirst && hasGemini) {
            try {
                aiResult = callGeminiAudio(audioBytes, mimeType, hint, geminiKey);
                aiKeyService.recordSuccess();
            } catch (Exception ex) {
                lastError = ex;
                log.warn("VoiceRx Gemini failed: {}", ex.getMessage());
                aiKeyService.recordFailure("VoiceRx Gemini: " + ex.getMessage());
            }
        }

        if (aiResult == null && hasOpenai && (tryOpenaiFirst || "AUTO".equals(provider))) {
            try {
                aiResult = callOpenAiAudio(audioBytes, mimeType, fileExt, hint, openaiKey);
                aiKeyService.recordSuccess();
            } catch (Exception ex) {
                lastError = ex;
                log.warn("VoiceRx OpenAI failed: {}", ex.getMessage());
                aiKeyService.recordFailure("VoiceRx OpenAI: " + ex.getMessage());
            }
        }

        if (aiResult == null) {
            String msg = lastError != null && lastError.getMessage() != null
                    ? lastError.getMessage()
                    : "Unable to process voice prescription right now.";
            throw new IllegalStateException("AI Voice Rx failed: " + msg);
        }

        List<VoiceRxMedicineItem> matchedItems = matchAgainstCatalogue(aiResult.items(), tenantId);

        return VoiceRxResponse.builder()
                .transcript(aiResult.transcript())
                .detectedLanguage(aiResult.detectedLanguage())
                .provider(aiResult.provider())
                .model(aiResult.model())
                .medicines(matchedItems)
                .build();
    }

    private AiResult callGeminiAudio(byte[] audioBytes, String mimeType, String hint, String apiKey) throws Exception {
        String configuredModel = safeTrim(aiKeyService.getGeminiModel());
        LinkedHashSet<String> models = new LinkedHashSet<>();
        if (!configuredModel.isEmpty())
            models.add(configuredModel);
        models.add("gemini-2.5-flash");
        models.add("gemini-flash-lite-latest");

        String base64Audio = Base64.getEncoder().encodeToString(audioBytes);
        String prompt = buildVoiceRxPrompt(hint);

        Map<String, Object> body = Map.of(
                "contents", List.of(Map.of(
                        "parts", List.of(
                                Map.of("inline_data", Map.of(
                                        "mime_type", mimeType,
                                        "data", base64Audio)),
                                Map.of("text", prompt)))),
                "generationConfig", Map.of(
                        "temperature", 0.0,
                        "maxOutputTokens", 4096,
                        "response_mime_type", "application/json"));
        String payload = objectMapper.writeValueAsString(body);
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();

        Exception lastErr = null;
        for (String model : models) {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(Math.max(25, timeoutSeconds)))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 404 || resp.statusCode() == 429 || resp.statusCode() == 503) {
                String detail = extractRemoteError(resp.body());
                lastErr = new IllegalStateException("Gemini model " + model + " returned HTTP " + resp.statusCode()
                        + (detail.isEmpty() ? "" : ": " + detail));
                log.warn("VoiceRx Gemini fallback: {}", lastErr.getMessage());
                continue;
            }
            if (resp.statusCode() >= 400) {
                String detail = extractRemoteError(resp.body());
                String msg = "Gemini API returned HTTP " + resp.statusCode() + (detail.isEmpty() ? "" : ": " + detail);
                log.warn("VoiceRx Gemini error: {}", msg);
                throw new IllegalStateException(msg);
            }

            JsonNode root = objectMapper.readTree(resp.body());
            String jsonText = extractGeminiText(root);
            return parseAiResponse(jsonText, "GEMINI", model);
        }
        throw lastErr != null ? lastErr : new IllegalStateException("No available Gemini model responded.");
    }

    private String extractGeminiText(JsonNode root) {
        JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
        if (parts.isArray()) {
            for (JsonNode p : parts) {
                String t = p.path("text").asText("");
                if (!t.isBlank())
                    return t;
            }
        }
        return "";
    }

    private AiResult callOpenAiAudio(byte[] audioBytes, String mimeType, String fileExt, String hint, String apiKey)
            throws Exception {
        String baseUrl = openaiBaseUrl.replaceAll("/+$", "");
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();

        // Step 1: Transcribe audio via Whisper (handles English, Hindi, Kannada, mixed
        // speech)
        String boundary = "----CuraMatrixVoiceRx" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        writeFormField(baos, boundary, "model", "whisper-1");
        if ("en".equalsIgnoreCase(hint) || "hi".equalsIgnoreCase(hint) || "kn".equalsIgnoreCase(hint)) {
            writeFormField(baos, boundary, "language", hint.toLowerCase(Locale.ROOT));
        }
        writeFormField(baos, boundary, "prompt",
                "Doctor prescription dictation in English, Hindi, or Kannada (India). Common terms: Dolo 650, Pan D, Augmentin 625, Azithromycin, Pantoprazole, Cetirizine, OD, BD, TID, SOS, 1-0-1, 1-0-0, after food, before food, khane ke baad, khaali pet, subah, raat, din, oota aadmele, ootada munche, beligge, ratri, dina, vaara.");
        writeFilePart(baos, boundary, "file", "dictation." + fileExt, mimeType, audioBytes);
        baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest whisperReq = HttpRequest.newBuilder(URI.create(baseUrl + "/audio/transcriptions"))
                .timeout(Duration.ofSeconds(Math.max(30, timeoutSeconds)))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();

        HttpResponse<String> whisperResp = client.send(whisperReq, HttpResponse.BodyHandlers.ofString());
        if (whisperResp.statusCode() >= 400) {
            String detail = extractRemoteError(whisperResp.body());
            throw new IllegalStateException("OpenAI Whisper returned HTTP " + whisperResp.statusCode()
                    + (detail.isEmpty() ? "" : ": " + detail));
        }

        String transcript = objectMapper.readTree(whisperResp.body()).path("text").asText("").trim();
        if (transcript.isEmpty()) {
            return new AiResult("", "unknown", "OPENAI", "whisper-1", List.of());
        }

        // Step 2: Parse transcript into structured English prescription JSON
        String chatModel = safeTrim(aiKeyService.getOpenaiModel());
        if (chatModel.isEmpty())
            chatModel = "gpt-4o-mini";

        Map<String, Object> chatBody = Map.of(
                "model", chatModel,
                "temperature", 0.0,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", buildVoiceRxPrompt(hint)),
                        Map.of("role", "user", "content", "Doctor's spoken transcript:\n" + transcript)));

        HttpRequest chatReq = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(Math.max(25, timeoutSeconds)))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(chatBody)))
                .build();

        HttpResponse<String> chatResp = client.send(chatReq, HttpResponse.BodyHandlers.ofString());
        if (chatResp.statusCode() >= 400) {
            String detail = extractRemoteError(chatResp.body());
            throw new IllegalStateException("OpenAI Chat returned HTTP " + chatResp.statusCode()
                    + (detail.isEmpty() ? "" : ": " + detail));
        }

        String jsonText = objectMapper.readTree(chatResp.body())
                .path("choices").path(0).path("message").path("content").asText("");
        AiResult parsed = parseAiResponse(jsonText, "OPENAI", "whisper-1+" + chatModel);
        String finalTranscript = parsed.transcript().isBlank() ? transcript : parsed.transcript();
        return new AiResult(finalTranscript, parsed.detectedLanguage(), parsed.provider(), parsed.model(),
                parsed.items());
    }

    private AiResult parseAiResponse(String rawText, String provider, String model) throws Exception {
        String cleaned = rawText == null ? "" : rawText.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
        }
        if (cleaned.isEmpty()) {
            return new AiResult("", "unknown", provider, model, List.of());
        }

        JsonNode root = objectMapper.readTree(cleaned);
        String transcript = "";
        String detectedLanguage = "mixed";
        JsonNode medsNode;

        if (root.isArray()) {
            medsNode = root;
        } else {
            transcript = root.path("transcript").asText("").trim();
            detectedLanguage = root.path("detectedLanguage").asText("mixed").trim();
            medsNode = root.path("medicines");
        }

        List<RawParsedMed> items = new ArrayList<>();
        if (medsNode != null && medsNode.isArray()) {
            for (JsonNode n : medsNode) {
                String name = n.path("name").asText("").trim();
                if (name.length() < 2)
                    continue;

                String strength = n.path("strength").asText("").trim();
                String rawForm = n.path("form").asText("").trim().toUpperCase(Locale.ROOT);
                String form = VALID_FORMS.contains(rawForm) ? rawForm : "";

                Integer am = parseOptionalDose(n.path("am"));
                Integer noon = parseOptionalDose(n.path("noon"));
                Integer pm = parseOptionalDose(n.path("pm"));

                String rawTiming = n.path("timing").asText("").trim();
                String timing = "";
                if (VALID_TIMINGS.contains(rawTiming)) {
                    timing = rawTiming;
                } else if (rawTiming.equalsIgnoreCase("LOCAL")) {
                    timing = "Local";
                }

                Integer durationDays = parseOptionalInt(n.path("durationDays"));
                if (durationDays != null) {
                    durationDays = Math.max(1, Math.min(365, durationDays));
                }

                boolean sos = n.path("sos").asBoolean(false);
                String instructions = n.path("instructions").asText("").trim();
                boolean needsReview = n.path("needsReview").asBoolean(false);
                String reviewReason = n.path("reviewReason").asText("").trim();

                List<String> missing = new ArrayList<>();
                if (strength.isEmpty())
                    missing.add("strength");
                if (am == null && noon == null && pm == null && !sos)
                    missing.add("dosage schedule");
                if (timing.isEmpty())
                    missing.add("food timing");
                if (durationDays == null && !sos)
                    missing.add("duration");
                if (!missing.isEmpty()) {
                    needsReview = true;
                    String autoReason = "Not stated in dictation: " + String.join(", ", missing);
                    reviewReason = reviewReason.isEmpty() ? autoReason : reviewReason + "; " + autoReason;
                }

                items.add(new RawParsedMed(name, strength, form, am, noon, pm, timing, durationDays, sos, instructions,
                        needsReview, reviewReason));
            }
        }
        return new AiResult(transcript, detectedLanguage, provider, model, items);
    }

    private List<VoiceRxMedicineItem> matchAgainstCatalogue(List<RawParsedMed> rawItems, Long tenantId) {
        List<VoiceRxMedicineItem> out = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        for (RawParsedMed raw : rawItems) {
            Medicine best = null;
            int bestScore = 0;

            String core = normalizeMedText(raw.name());
            String firstToken = Arrays.stream(core.split(" "))
                    .filter(t -> t.length() >= 2)
                    .findFirst()
                    .orElse(raw.name());

            LinkedHashSet<String> queries = new LinkedHashSet<>();
            queries.add(raw.name());
            if (!core.isBlank() && !core.equalsIgnoreCase(raw.name()))
                queries.add(core);
            if (firstToken.length() >= 2)
                queries.add(firstToken);

            for (String q : queries) {
                List<Medicine> candidates = medicineRepository.searchActiveForTenant(q, tenantId,
                        PageRequest.of(0, 20));
                for (Medicine cand : candidates) {
                    int score = scoreCatalogMatch(raw.name(), raw.strength(), cand);
                    if (score > bestScore) {
                        bestScore = score;
                        best = cand;
                    }
                }
                if (bestScore >= 92)
                    break;
            }

            boolean matched = best != null && bestScore >= MATCH_THRESHOLD;
            Long medId = matched ? best.getId() : null;
            String finalName = matched ? best.getName() : raw.name();
            String finalStrength = matched
                    ? (safeTrim(best.getStrength()).isEmpty() ? raw.strength() : best.getStrength().trim())
                    : raw.strength();
            String finalForm = matched
                    ? (safeTrim(best.getForm()).isEmpty() ? raw.form() : best.getForm().trim().toUpperCase(Locale.ROOT))
                    : raw.form();

            boolean needsReview = raw.needsReview();
            String reviewReason = raw.reviewReason();
            if (!matched) {
                needsReview = true;
                String matchNote = "Not unambiguously matched in hospital catalogue; verify medicine name";
                reviewReason = reviewReason.isEmpty() ? matchNote : reviewReason + "; " + matchNote;
            }

            String dedupKey = medId != null ? ("ID:" + medId) : ("NM:" + finalName.toLowerCase(Locale.ROOT));
            if (!seenKeys.add(dedupKey))
                continue;

            out.add(VoiceRxMedicineItem.builder()
                    .spokenName(raw.name())
                    .medicineId(medId)
                    .custom(!matched)
                    .name(finalName)
                    .strength(finalStrength)
                    .form(finalForm)
                    .am(raw.am())
                    .noon(raw.noon())
                    .pm(raw.pm())
                    .timing(raw.timing())
                    .durationDays(raw.durationDays())
                    .sos(raw.sos())
                    .instructions(raw.instructions())
                    .matchScore(bestScore)
                    .needsReview(needsReview)
                    .reviewReason(reviewReason)
                    .build());
        }
        return out;
    }

    private String buildVoiceRxPrompt(String hint) {
        String langNote = switch (hint.toLowerCase(Locale.ROOT)) {
            case "en" -> "Expected language: Indian English.";
            case "hi" -> "Expected language: Hindi (or Hinglish mixed with English medicine names).";
            case "kn" -> "Expected language: Kannada (or Kanglish mixed with English medicine names).";
            default -> "Expected languages: English, Hindi, Kannada, or mixed speech (Hinglish / Kanglish).";
        };
        return """
                You are a clinical transcription and medical language correction assistant for CuraMatrix (NOT a doctor, diagnostician, or prescriber).
                %s
                Listen carefully to the doctor's spoken prescription and extract ONLY explicitly prescribed medications into strictly valid JSON.

                FINAL PRIORITY: SOURCE ACCURACY > CLINICAL SAFETY > MEANING PRESERVATION > GRAMMAR > DOCUMENTATION COMPLETENESS.

                Common Hindi & Kannada clinical phrases to understand accurately:
                - Hindi timing: subah (morning/am=1), dopahar (afternoon/noon=1), shaam/raat/sone se pehle (night/pm=1), khane ke baad (AF), khane se pehle / khaali pet (BF), din mein do baar (1-0-1), teen baar (1-1-1), ek baar (1-0-0), zaroorat padne par (sos=true), paanch din (5 days), saat din (7 days), ek hafta (7 days), ek mahina (30 days).
                - Kannada timing: beligge (morning/am=1), madhyahna (afternoon/noon=1), sanje/ratri/malaguva munche (night/pm=1), oota aadmele / oota aada mele (AF), ootada munche / khali hotte (BF), dinakke eradu sala (1-0-1), mooru sala (1-1-1), ondu sala (1-0-0), bekadaga / avashyakate iddaga (sos=true), aidu dina (5 days), elu dina (7 days), ondu vaara (7 days), eradu vaara (14 days), ondu tingalu (30 days).
                - English abbreviations: OD (1-0-0), BD/BID (1-0-1), TID/TDS (1-1-1), HS (0-0-1), QID (1-1-1), AF (after food), BF (before food), WF (with food), SOS (sos=true).

                STRICT ZERO-ASSUMPTION RULES:
                1. Output medicine names, strengths, and instructions in English (Latin script), preserving exact spoken meaning.
                2. Correct spelling ONLY when unambiguous. NEVER guess a medicine from pronunciation alone or replace an unclear term with a similar-sounding/probable drug.
                3. Do NOT invent or hallucinate medicines that were not spoken. Do NOT include patient-reported history or self-medication as new prescriptions. If no medicine is explicitly prescribed, return "medicines": [].
                4. Do NOT default or guess missing strength, form, am, noon, pm, timing, durationDays, or instructions. Use null for unstated integers (am, noon, pm, durationDays) and "" for unstated strings (strength, form, timing, instructions).
                5. If any medicine name, strength, dosage, timing, or instruction is unclear, incomplete, or contradictory, set "needsReview": true and explain clearly in "reviewReason" WITHOUT suggesting a replacement medicine.
                6. Return ONLY this exact JSON object (no markdown, no explanation):
                {
                  "transcript": "verbatim English summary of ONLY what the doctor said",
                  "detectedLanguage": "en | hi | kn | mixed",
                  "medicines": [
                    {
                      "name": "",
                      "strength": "",
                      "form": "",
                      "am": null,
                      "noon": null,
                      "pm": null,
                      "timing": "",
                      "durationDays": null,
                      "sos": false,
                      "instructions": "",
                      "needsReview": false,
                      "reviewReason": ""
                    }
                  ]
                }
                Allowed "form" values (only when explicitly stated, else ""): TABLET, CAPSULE, SYRUP, CREAM, OINTMENT, GEL, SERUM, DROPS, INHALER, INJECTION.
                Allowed "timing" values (only when explicitly stated, else ""): AF, BF, WF, Local.
                """
                .formatted(langNote);
    }

    private String normalizeMedText(String s) {
        if (s == null)
            return "";
        String t = CLEAN_PATTERN.matcher(s.toLowerCase(Locale.ROOT)).replaceAll(" ");
        t = FORM_WORD_PATTERN.matcher(t).replaceAll(" ");
        return t.replaceAll("\\s+", " ").trim();
    }

    private int scoreCatalogMatch(String spokenName, String spokenStrength, Medicine candidate) {
        String q = normalizeMedText(spokenName);
        if (q.isEmpty())
            return 0;

        String cName = normalizeMedText(candidate.getName());
        String cBrand = normalizeMedText(candidate.getBrand());
        String cGeneric = normalizeMedText(candidate.getGenericName());
        String cStrNorm = normalizeMedText(candidate.getStrength());
        String cFull = (cName + " " + cStrNorm + " " + cBrand + " " + cGeneric).trim();
        String sStr = safeTrim(spokenStrength).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        String cStr = safeTrim(candidate.getStrength()).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");

        if (cName.equals(q) || (!cBrand.isEmpty() && cBrand.equals(q)) || (!cGeneric.isEmpty() && cGeneric.equals(q))) {
            return (!sStr.isEmpty() && !cStr.isEmpty() && (cStr.contains(sStr) || sStr.contains(cStr))) ? 100 : 95;
        }
        if ((!cName.isEmpty() && cName.startsWith(q)) || (!cName.isEmpty() && q.startsWith(cName))) {
            return (!sStr.isEmpty() && cName.replaceAll("\\s+", "").contains(sStr)) ? 92 : 85;
        }
        String[] qTokens = Arrays.stream(q.split(" ")).filter(t -> t.length() >= 2).toArray(String[]::new);
        if (qTokens.length > 0 && Arrays.stream(qTokens).allMatch(cFull::contains)) {
            return 80 + (!sStr.isEmpty() && cFull.replaceAll("\\s+", "").contains(sStr) ? 10 : 0);
        }
        if (q.length() >= 4 && cName.contains(q))
            return 75;
        return 0;
    }

    private Integer parseOptionalInt(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull())
            return null;
        if (node.isNumber())
            return node.asInt();
        String s = node.asText("").trim();
        if (s.isEmpty())
            return null;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer parseOptionalDose(JsonNode node) {
        Integer v = parseOptionalInt(node);
        return v == null ? null : clampDose(v);
    }

    private int clampDose(int v) {
        return Math.max(0, Math.min(3, v));
    }

    private String normalizeMimeType(String rawMime, String filename) {
        String base = rawMime != null ? rawMime.split(";")[0].trim().toLowerCase(Locale.ROOT) : "";
        if (base.isEmpty() && filename != null) {
            String f = filename.toLowerCase(Locale.ROOT);
            if (f.endsWith(".ogg"))
                base = "audio/ogg";
            else if (f.endsWith(".mp4") || f.endsWith(".m4a"))
                base = "audio/mp4";
            else if (f.endsWith(".mp3"))
                base = "audio/mpeg";
            else if (f.endsWith(".wav"))
                base = "audio/wav";
            else
                base = "audio/webm";
        }
        return switch (base) {
            case "audio/webm", "audio/ogg", "audio/mp4", "audio/x-m4a", "audio/mpeg", "audio/wav", "audio/aac",
                    "audio/flac" ->
                "audio/x-m4a".equals(base) ? "audio/mp4" : base;
            case "video/webm" -> "audio/webm";
            default -> "audio/webm";
        };
    }

    private String extensionForMime(String mime) {
        return switch (mime) {
            case "audio/ogg" -> "ogg";
            case "audio/mp4" -> "m4a";
            case "audio/mpeg" -> "mp3";
            case "audio/wav" -> "wav";
            case "audio/aac" -> "aac";
            case "audio/flac" -> "flac";
            default -> "webm";
        };
    }

    private void writeFormField(ByteArrayOutputStream out, String boundary, String name, String value)
            throws Exception {
        String part = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n";
        out.write(part.getBytes(StandardCharsets.UTF_8));
    }

    private void writeFilePart(ByteArrayOutputStream out, String boundary, String fieldName, String filename,
            String contentType, byte[] data) throws Exception {
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + fieldName + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private String extractRemoteError(String body) {
        if (body == null || body.isBlank())
            return "";
        try {
            JsonNode errNode = objectMapper.readTree(body).path("error");
            String msg = errNode.path("message").asText("").trim();
            if (!msg.isEmpty()) {
                return msg.length() > 180 ? msg.substring(0, 180) + "..." : msg;
            }
        } catch (Exception ignored) {
            // fallback below
        }
        String flat = body.replaceAll("\\s+", " ").trim();
        return flat.length() > 180 ? flat.substring(0, 180) + "..." : flat;
    }

    private String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private String safeUpper(String s, String fallback) {
        String t = safeTrim(s);
        return t.isEmpty() ? fallback : t.toUpperCase(Locale.ROOT);
    }

    private record RawParsedMed(
            String name, String strength, String form,
            Integer am, Integer noon, Integer pm, String timing,
            Integer durationDays, boolean sos, String instructions,
            boolean needsReview, String reviewReason) {
    }

    private record AiResult(
            String transcript, String detectedLanguage,
            String provider, String model, List<RawParsedMed> items) {
    }
}
