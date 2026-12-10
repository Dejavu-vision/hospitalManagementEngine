package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.AiTemplateDtos.*;
import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.*;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decoupled AI orchestration service for Laboratory Investigation Template Generation,
 * Document Extraction, Validation, Non-Destructive Refinement Diffing, History, and Retry.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiTemplateGenerationService {

    private static final Pattern NUM_RANGE_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[-–to]+\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern UNIT_PATTERN = Pattern.compile("\\b(g/dL|mg/dL|mmol/L|mEq/L|U/L|IU/L|uIU/mL|ng/dL|ng/mL|pg/mL|ug/dL|10\\^3/uL|10\\^6/uL|cells/uL|mm/hr|fL|pg|%|pH)\\b", Pattern.CASE_INSENSITIVE);

    private final AiTemplateGenerationRequestRepository requestRepository;
    private final AiTemplateGenerationResultRepository resultRepository;
    private final InvestigationMasterRepository masterRepository;
    private final HospitalInvestigationRepository hospInvRepository;
    private final TemplateDocumentService documentService;
    private final TemplateDocumentExtractor documentExtractor;
    private final InvestigationTemplateService templateService;
    private final AiTemplateValidator validator;
    private final LabAuditService auditService;
    private final PlatformAiKeyService aiKeyService;
    private final ObjectMapper objectMapper;

    private String resolveProvider() {
        if ("FAIL_SIMULATED".equalsIgnoreCase(configuredProvider)) return "FAIL_SIMULATED";
        if (aiKeyService != null && aiKeyService.getProvider() != null && !aiKeyService.getProvider().isBlank()) {
            return aiKeyService.getProvider().trim().toUpperCase(Locale.ROOT);
        }
        return configuredProvider != null ? configuredProvider.trim().toUpperCase(Locale.ROOT) : "AUTO";
    }

    private String resolveGeminiKey() {
        if (aiKeyService != null && aiKeyService.getGeminiApiKey() != null && !aiKeyService.getGeminiApiKey().isBlank()) {
            return aiKeyService.getGeminiApiKey().trim();
        }
        return geminiApiKey != null ? geminiApiKey.trim() : "";
    }

    private String resolveGeminiModel() {
        if (aiKeyService != null && aiKeyService.getGeminiModel() != null && !aiKeyService.getGeminiModel().isBlank()) {
            return aiKeyService.getGeminiModel().trim();
        }
        return geminiModel != null ? geminiModel.trim() : "gemini-2.0-flash";
    }

    private String resolveOpenAiKey() {
        if (aiKeyService != null && aiKeyService.getOpenaiApiKey() != null && !aiKeyService.getOpenaiApiKey().isBlank()) {
            return aiKeyService.getOpenaiApiKey().trim();
        }
        return openaiApiKey != null ? openaiApiKey.trim() : "";
    }

    private String resolveOpenAiModel() {
        if (aiKeyService != null && aiKeyService.getOpenaiModel() != null && !aiKeyService.getOpenaiModel().isBlank()) {
            return aiKeyService.getOpenaiModel().trim();
        }
        return openaiModel != null ? openaiModel.trim() : "gpt-4o-mini";
    }

    @Value("${ai.template.provider:AUTO}")
    private String configuredProvider;

    @Value("${ai.template.timeout-seconds:45}")
    private int timeoutSeconds;

    @Value("${ai.template.gemini.api-key:}")
    private String geminiApiKey;

    @Value("${ai.template.gemini.model:gemini-2.0-flash}")
    private String geminiModel;

    @Value("${ai.template.openai.api-key:}")
    private String openaiApiKey;

    @Value("${ai.template.openai.base-url:https://api.openai.com/v1}")
    private String openaiBaseUrl;

    @Value("${ai.template.openai.model:gpt-4o-mini}")
    private String openaiModel;

    @Transactional
    public AiTemplateGenerationResponse generateOrExtract(Long tenantId, AiTemplateGenerateRequest req) {
        String scope = "MASTER".equalsIgnoreCase(req.getTargetScope()) ? "MASTER" : "HOSPITAL";
        if ("MASTER".equals(scope) && tenantId != null) {
            throw new SecurityException("Hospital users cannot invoke Master AI generation.");
        }

        TemplateSourceDocument doc = req.getSourceDocumentId() != null
                ? documentService.getOwnedDocument(req.getSourceDocumentId(), tenantId)
                : null;

        AiGenerationMode mode = doc != null ? AiGenerationMode.DOCUMENT_EXTRACT : AiGenerationMode.GENERATE;
        String invName = (req.getInvestigationName() != null && !req.getInvestigationName().isBlank())
                ? req.getInvestigationName().trim()
                : (doc != null ? stripExtension(doc.getOriginalFileName()) : "Laboratory Investigation");

        User actor = auditService.resolveCurrentUser();
        AiTemplateGenerationRequest genReq = requestRepository.save(AiTemplateGenerationRequest.builder()
                .tenantId(tenantId)
                .requestedByUserId(actor != null ? actor.getId() : null)
                .requestedByName(actor != null ? actor.getFullName() : "Administrator")
                .targetScope(scope)
                .targetInvestigationId(req.getTargetInvestigationId())
                .investigationName(invName)
                .categoryName(req.getCategoryName())
                .instructions(req.getInstructions())
                .mode(mode)
                .sourceDocument(doc)
                .status(AiGenerationStatus.PENDING)
                .build());

        return executeGeneration(genReq, req.isSaveAsDraft());
    }

    @Transactional
    public AiTemplateGenerationResponse retryGeneration(Long tenantId, Long requestId, boolean saveAsDraft) {
        AiTemplateGenerationRequest genReq = (tenantId == null
                ? requestRepository.findByIdAndTenantIdIsNull(requestId)
                : requestRepository.findByIdAndTenantId(requestId, tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("AiTemplateGenerationRequest", "id", requestId));

        genReq.setRetryCount((genReq.getRetryCount() != null ? genReq.getRetryCount() : 0) + 1);
        genReq.setStatus(AiGenerationStatus.PENDING);
        genReq.setErrorMessage(null);
        requestRepository.save(genReq);
        return executeGeneration(genReq, saveAsDraft);
    }

    private AiTemplateGenerationResponse executeGeneration(AiTemplateGenerationRequest genReq, boolean saveAsDraft) {
        long start = System.currentTimeMillis();
        Long tenantId = genReq.getTenantId();
        TemplateSourceDocument doc = genReq.getSourceDocument();

        try {
            TemplateProvenance defaultProv = doc != null
                    ? TemplateProvenance.DOCUMENT_EXTRACTED
                    : TemplateProvenance.AI_SUGGESTED;
            String defaultSrcRef = doc != null
                    ? ("Document: " + doc.getOriginalFileName())
                    : "AI Template Assistant (Requires Clinical Review)";

            AiDraftOutcome outcome = invokeConfiguredAiOrBuiltIn(genReq, doc);
            genReq.setModelProvider(outcome.provider());
            genReq.setModelName(outcome.model());

            List<String> validationWarnings = validator.validateAndNormalize(
                    outcome.draft(), defaultProv, defaultSrcRef);
            List<String> combinedWarnings = new ArrayList<>(outcome.warnings());
            combinedWarnings.addAll(validationWarnings);

            outcome.draft().setStatus(TemplateVersionStatus.AI_GENERATED);
            outcome.draft().setSourceDocumentId(doc != null ? doc.getId() : null);
            outcome.draft().setAiGenerationRequestId(genReq.getId());
            if (outcome.draft().getEffectiveDate() == null) {
                outcome.draft().setEffectiveDate(LocalDate.now());
            }

            Long savedVersionId = null;
            TemplateVersionDto finalDraft = outcome.draft();
            if (saveAsDraft && genReq.getTargetInvestigationId() != null) {
                InvestigationMaster master = null;
                HospitalInvestigation hosp = null;
                if ("MASTER".equals(genReq.getTargetScope())) {
                    master = masterRepository.findById(genReq.getTargetInvestigationId())
                            .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", genReq.getTargetInvestigationId()));
                } else {
                    hosp = hospInvRepository.findByIdAndTenantId(genReq.getTargetInvestigationId(), tenantId)
                            .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", genReq.getTargetInvestigationId()));
                }
                finalDraft = templateService.saveDraftForOwner(tenantId, master, hosp, outcome.draft());
                savedVersionId = finalDraft.getId();
            }

            long elapsed = System.currentTimeMillis() - start;
            genReq.setStatus(AiGenerationStatus.COMPLETED);
            genReq.setDurationMs(elapsed);
            genReq.setCompletedAt(LocalDateTime.now());
            requestRepository.save(genReq);

            resultRepository.save(AiTemplateGenerationResult.builder()
                    .request(genReq)
                    .tenantId(tenantId)
                    .structuredResponseJson(safeJson(finalDraft))
                    .extractedSummaryJson(safeJson(outcome.extractedSummary()))
                    .validationWarningsJson(safeJson(combinedWarnings))
                    .suggestedLayout(finalDraft.getTemplateType() != null ? finalDraft.getTemplateType().name() : null)
                    .acceptedVersionId(savedVersionId)
                    .appliedChangeSummary("Generated " + finalDraft.getParameters().size() + " parameters (" + genReq.getMode() + ")")
                    .build());

            auditService.record(tenantId, "AiTemplateGeneration", genReq.getId(), "GENERATE_TEMPLATE",
                    "AI " + genReq.getMode() + " via " + outcome.provider() + " for " + genReq.getInvestigationName(),
                    null, null);

            return AiTemplateGenerationResponse.builder()
                    .requestId(genReq.getId())
                    .mode(genReq.getMode())
                    .status(AiGenerationStatus.COMPLETED)
                    .modelProvider(outcome.provider())
                    .modelName(outcome.model())
                    .durationMs(elapsed)
                    .validationWarnings(combinedWarnings)
                    .extractedSummary(outcome.extractedSummary())
                    .suggestedVersion(finalDraft)
                    .savedVersionId(savedVersionId)
                    .createdAt(genReq.getCreatedAt())
                    .build();
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - start;
            log.warn("AI template generation failed for requestId={}: {}", genReq.getId(), ex.getMessage());
            genReq.setStatus(AiGenerationStatus.FAILED);
            genReq.setDurationMs(elapsed);
            genReq.setErrorMessage(ex.getMessage());
            genReq.setCompletedAt(LocalDateTime.now());
            requestRepository.save(genReq);

            return AiTemplateGenerationResponse.builder()
                    .requestId(genReq.getId())
                    .mode(genReq.getMode())
                    .status(AiGenerationStatus.FAILED)
                    .modelProvider(genReq.getModelProvider() != null ? genReq.getModelProvider() : configuredProvider)
                    .modelName(genReq.getModelName())
                    .durationMs(elapsed)
                    .errorMessage(ex.getMessage())
                    .validationWarnings(List.of("AI generation failed safely without modifying existing saved templates. Review error and click Retry."))
                    .createdAt(genReq.getCreatedAt())
                    .build();
        }
    }

    @Transactional
    public AiTemplateRefineResponse refineDraft(Long tenantId, AiTemplateRefineRequest req) {
        if (req.getInstruction() == null || req.getInstruction().isBlank()) {
            throw new IllegalArgumentException("Refinement instruction is required.");
        }
        String scope = "MASTER".equalsIgnoreCase(req.getTargetScope()) ? "MASTER" : "HOSPITAL";
        TemplateSourceDocument doc = req.getSourceDocumentId() != null
                ? documentService.getOwnedDocument(req.getSourceDocumentId(), tenantId)
                : null;

        User actor = auditService.resolveCurrentUser();
        AiTemplateGenerationRequest genReq = requestRepository.save(AiTemplateGenerationRequest.builder()
                .tenantId(tenantId)
                .requestedByUserId(actor != null ? actor.getId() : null)
                .requestedByName(actor != null ? actor.getFullName() : "Administrator")
                .targetScope(scope)
                .targetInvestigationId(req.getTargetInvestigationId())
                .investigationName(req.getCurrentDraft() != null && req.getCurrentDraft().getTemplateName() != null
                        ? req.getCurrentDraft().getTemplateName() : "Investigation Draft")
                .instructions(req.getInstruction().trim())
                .mode(AiGenerationMode.REFINE_DRAFT)
                .sourceDocument(doc)
                .status(AiGenerationStatus.PENDING)
                .build());

        long start = System.currentTimeMillis();
        try {
            TemplateVersionDto current = req.getCurrentDraft() != null ? req.getCurrentDraft()
                    : TemplateVersionDto.builder().parameters(List.of()).build();

            AiTemplateRefineResponse diff = computeRefinementDiff(current, req.getInstruction().trim(), doc);
            diff.setRequestId(genReq.getId());
            diff.setStatus(AiGenerationStatus.COMPLETED);

            genReq.setModelProvider(diff.getModelProvider());
            genReq.setModelName(diff.getModelName());
            genReq.setStatus(AiGenerationStatus.COMPLETED);
            genReq.setDurationMs(System.currentTimeMillis() - start);
            genReq.setCompletedAt(LocalDateTime.now());
            requestRepository.save(genReq);

            resultRepository.save(AiTemplateGenerationResult.builder()
                    .request(genReq)
                    .tenantId(tenantId)
                    .structuredResponseJson(safeJson(diff))
                    .validationWarningsJson(safeJson(diff.getWarnings()))
                    .suggestedLayout(diff.getSuggestedLayout())
                    .appliedChangeSummary(diff.getSummary())
                    .build());

            return diff;
        } catch (Exception ex) {
            genReq.setStatus(AiGenerationStatus.FAILED);
            genReq.setErrorMessage(ex.getMessage());
            genReq.setDurationMs(System.currentTimeMillis() - start);
            genReq.setCompletedAt(LocalDateTime.now());
            requestRepository.save(genReq);

            return AiTemplateRefineResponse.builder()
                    .requestId(genReq.getId())
                    .status(AiGenerationStatus.FAILED)
                    .instruction(req.getInstruction())
                    .errorMessage(ex.getMessage())
                    .warnings(List.of("AI refinement failed safely. Your current manual draft remains untouched."))
                    .changes(List.of())
                    .build();
        }
    }

    @Transactional
    public AiInvestigationOnboardingResponse onboardInvestigation(Long tenantId, AiInvestigationOnboardingRequest req) {
        String scope = "MASTER".equalsIgnoreCase(req.getTargetScope()) ? "MASTER" : "HOSPITAL";
        if ("MASTER".equals(scope) && tenantId != null) {
            throw new SecurityException("Hospital users cannot invoke Master AI onboarding.");
        }
        TemplateSourceDocument doc = req.getSourceDocumentId() != null
                ? documentService.getOwnedDocument(req.getSourceDocumentId(), tenantId)
                : null;
        String rawPrompt = (req.getPrompt() != null && !req.getPrompt().isBlank())
                ? req.getPrompt().trim()
                : (doc != null ? stripExtension(doc.getOriginalFileName()) : null);
        if (rawPrompt == null || rawPrompt.isBlank()) {
            throw new IllegalArgumentException("Enter an investigation name/prompt (e.g. 'RBC') or attach a sample document.");
        }

        User actor = auditService.resolveCurrentUser();
        AiTemplateGenerationRequest genReq = requestRepository.save(AiTemplateGenerationRequest.builder()
                .tenantId(tenantId)
                .requestedByUserId(actor != null ? actor.getId() : null)
                .requestedByName(actor != null ? actor.getFullName() : "Administrator")
                .targetScope(scope)
                .investigationName(rawPrompt.length() > 200 ? rawPrompt.substring(0, 200) : rawPrompt)
                .categoryName(req.getCategoryName())
                .instructions(rawPrompt)
                .mode(doc != null ? AiGenerationMode.DOCUMENT_EXTRACT : AiGenerationMode.GENERATE)
                .sourceDocument(doc)
                .status(AiGenerationStatus.PENDING)
                .build());

        long start = System.currentTimeMillis();
        try {
            String providerChoice = resolveProvider();
            if ("FAIL_SIMULATED".equals(providerChoice)) {
                throw new IllegalStateException("Configured AI provider is unreachable (simulated failure).");
            }
            String gKey = resolveGeminiKey();
            String oKey = resolveOpenAiKey();
            boolean hasGemini = !gKey.isBlank() && ("AUTO".equals(providerChoice) || "GEMINI".equals(providerChoice));
            boolean hasOpenAi = !oKey.isBlank() && ("AUTO".equals(providerChoice) || "OPENAI".equals(providerChoice));

            OnboardingOutcome outcome;
            if (hasGemini || hasOpenAi) {
                try {
                    outcome = callLlmForOnboarding(genReq, req.getCategoryName(), doc, hasGemini);
                    if (aiKeyService != null) aiKeyService.recordSuccess();
                } catch (Exception llmEx) {
                    if (aiKeyService != null) aiKeyService.recordFailure(llmEx.getMessage());
                    throw llmEx;
                }
            } else {
                outcome = synthesizeBuiltInOnboarding(genReq, req.getCategoryName(), doc);
            }

            TemplateProvenance prov = doc != null ? TemplateProvenance.DOCUMENT_EXTRACTED : TemplateProvenance.AI_SUGGESTED;
            String srcRef = doc != null ? ("Document: " + doc.getOriginalFileName()) : ("AI Onboarding: " + outcome.provider());
            List<String> valWarnings = validator.validateAndNormalize(outcome.template(), prov, srcRef);
            List<String> allWarnings = new ArrayList<>();
            if (outcome.warnings() != null) allWarnings.addAll(outcome.warnings());
            allWarnings.addAll(valWarnings);

            outcome.template().setStatus(TemplateVersionStatus.AI_GENERATED);
            outcome.template().setSourceDocumentId(doc != null ? doc.getId() : null);
            outcome.template().setAiGenerationRequestId(genReq.getId());

            long elapsed = System.currentTimeMillis() - start;
            genReq.setModelProvider(outcome.provider());
            genReq.setModelName(outcome.model());
            genReq.setStatus(AiGenerationStatus.COMPLETED);
            genReq.setDurationMs(elapsed);
            genReq.setCompletedAt(LocalDateTime.now());
            requestRepository.save(genReq);

            resultRepository.save(AiTemplateGenerationResult.builder()
                    .request(genReq)
                    .tenantId(tenantId)
                    .structuredResponseJson(safeJson(outcome))
                    .validationWarningsJson(safeJson(allWarnings))
                    .extractedSummaryJson(safeJson(outcome.extractedSummary()))
                    .build());

            return AiInvestigationOnboardingResponse.builder()
                    .requestId(genReq.getId())
                    .status(AiGenerationStatus.COMPLETED)
                    .modelProvider(outcome.provider())
                    .modelName(outcome.model())
                    .durationMs(elapsed)
                    .validationWarnings(allWarnings)
                    .extractedSummary(outcome.extractedSummary())
                    .suggestedInvestigation(outcome.investigation())
                    .suggestedTemplate(outcome.template())
                    .createdAt(genReq.getCreatedAt())
                    .build();
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - start;
            log.warn("AI investigation onboarding failed for requestId={}: {}", genReq.getId(), ex.getMessage());
            genReq.setStatus(AiGenerationStatus.FAILED);
            genReq.setDurationMs(elapsed);
            genReq.setErrorMessage(ex.getMessage());
            genReq.setCompletedAt(LocalDateTime.now());
            requestRepository.save(genReq);

            return AiInvestigationOnboardingResponse.builder()
                    .requestId(genReq.getId())
                    .status(AiGenerationStatus.FAILED)
                    .modelProvider(configuredProvider)
                    .durationMs(elapsed)
                    .errorMessage(ex.getMessage())
                    .validationWarnings(List.of("AI onboarding failed safely. You can still enter fields manually."))
                    .createdAt(genReq.getCreatedAt())
                    .build();
        }
    }

    private OnboardingOutcome callLlmForOnboarding(AiTemplateGenerationRequest req, String categoryHint,
                                                   TemplateSourceDocument doc, boolean useGemini) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("Create a COMPLETE hospital laboratory investigation setup AND report template draft as strict JSON.\n");
        sb.append("User Request / Investigation Prompt: ").append(req.getInstructions()).append('\n');
        if (categoryHint != null && !categoryHint.isBlank()) sb.append("Preferred Category: ").append(categoryHint).append('\n');
        if (doc != null && doc.getExtractedRawText() != null && !doc.getExtractedRawText().isBlank()) {
            sb.append("Uploaded Source Document (").append(doc.getOriginalFileName()).append("):\n").append(doc.getExtractedRawText()).append('\n');
        }
        sb.append("""
                Return ONE strict JSON object with keys:
                {
                  "investigation": {
                    "code": "SHORT_UPPERCASE_CODE",
                    "name": "Standard Clinical Investigation Name",
                    "categoryCode": "HEMATOLOGY|BIOCHEMISTRY|CLINICAL_PATHOLOGY|MICROBIOLOGY|IMMUNOLOGY|SEROLOGY|HISTOPATHOLOGY|CYTOLOGY|MOLECULAR",
                    "categoryName": "Human Category Name",
                    "subcategory": "Subcategory",
                    "description": "Concise clinical description",
                    "investigationType": "SINGLE or PANEL",
                    "sampleType": "Whole Blood (EDTA), Serum, Urine, etc.",
                    "tubeName": "Container / tube with volume",
                    "tubeColor": "#hexcolor",
                    "specimenRequirements": "Volume & storage requirements",
                    "collectionInstructions": "Phlebotomy / collection guidance",
                    "processingMethodology": "Standard analyzer or assay methodology",
                    "turnaroundTime": "e.g. 2 Hours, 4 Hours, 48 Hours",
                    "fastingRequired": false,
                    "suggestedStandardPrice": 350
                  },
                  "template": {
                    "templateName": "Investigation Report Template",
                    "templateType": "SINGLE_VALUE|MULTI_PARAMETER|QUALITATIVE|CULTURE_SENSITIVITY|STRUCTURED_OBSERVATION|NARRATIVE",
                    "headerNotes": "Method or specimen note",
                    "footerNotes": "AI-suggested clinical draft — verify biological intervals before release.",
                    "warnings": ["..."],
                    "missingOrAmbiguousItems": ["..."],
                    "parameters": [
                      {
                        "parameterCode": "CODE",
                        "parameterName": "Parameter Name",
                        "description": "...",
                        "sectionGroup": "Section Heading",
                        "resultType": "NUMERIC|WHOLE_NUMBER|DECIMAL|TEXT|DROPDOWN|SINGLE_SELECT|MULTI_SELECT|BOOLEAN|POSITIVE_NEGATIVE|REACTIVE_NON_REACTIVE|PRESENT_ABSENT|NORMAL_ABNORMAL|STRUCTURED_OBSERVATION|NARRATIVE|REPEATING_GROUP",
                        "unit": "unit",
                        "decimalPrecision": 2,
                        "minPermitted": null,
                        "maxPermitted": null,
                        "criticalLow": null,
                        "criticalHigh": null,
                        "mandatory": true,
                        "reportVisible": true,
                        "displayOrder": 1,
                        "defaultValue": null,
                        "interpretationInstructions": "Brief clinical interpretation guide",
                        "calculationFormula": null,
                        "options": [{"optionValue":"...","optionLabel":"...","abnormal":false,"defaultSelected":false}],
                        "referenceRanges": [
                          {"gender":"MALE|FEMALE|null","ageGroup":"ADULT|PEDIATRIC|NEONATE|INFANT|GERIATRIC|ALL","unit":"...","lowValue":0,"highValue":0,"criticalLow":null,"criticalHigh":null,"qualitativeNormal":null,"displayText":"..."}
                        ]
                      }
                    ]
                  }
                }
                Rules: Always populate distinct MALE, FEMALE, and PEDIATRIC/NEONATE referenceRanges whenever clinically different, plus criticalLow/criticalHigh thresholds where applicable. Never omit standard parameters.
                """);

        String gModel = resolveGeminiModel();
        String gKey = resolveGeminiKey();
        String oModel = resolveOpenAiModel();
        String oKey = resolveOpenAiKey();
        String jsonText;
        String provider = useGemini ? "GEMINI" : "OPENAI";
        String model = useGemini ? gModel : oModel;
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

        if (useGemini) {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + gModel + ":generateContent?key=" + gKey;
            List<Map<String, Object>> parts = new ArrayList<>();
            parts.add(Map.of("text", sb.toString()));
            if (doc != null && documentExtractor.isBinaryVisualFormat(doc.getOriginalFileName(), doc.getContentType())) {
                byte[] fileBytes = Files.readAllBytes(Paths.get(doc.getStoragePath()));
                parts.add(Map.of("inline_data", Map.of(
                        "mime_type", doc.getContentType() != null ? doc.getContentType() : "application/pdf",
                        "data", Base64.getEncoder().encodeToString(fileBytes)
                )));
            }
            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of("parts", parts)),
                    "generationConfig", Map.of("temperature", 0.2, "response_mime_type", "application/json")
            );
            HttpResponse<String> resp = client.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) throw new IllegalStateException("Gemini API returned HTTP " + resp.statusCode());
            jsonText = objectMapper.readTree(resp.body()).path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
        } else {
            String url = openaiBaseUrl.replaceAll("/+$", "") + "/chat/completions";
            Map<String, Object> body = Map.of(
                    "model", oModel,
                    "temperature", 0.2,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(
                            Map.of("role", "system", "content", "You are a principal LIMS medical informaticist returning strict JSON for investigation onboarding."),
                            Map.of("role", "user", "content", sb.toString())
                    )
            );
            HttpResponse<String> resp = client.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + oKey)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) throw new IllegalStateException("OpenAI API returned HTTP " + resp.statusCode());
            jsonText = objectMapper.readTree(resp.body()).path("choices").path(0).path("message").path("content").asText("");
        }

        String clean = jsonText.trim().replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "");
        JsonNode root = objectMapper.readTree(clean);
        AiInvestigationSuggestionDto inv = root.has("investigation")
                ? objectMapper.treeToValue(root.get("investigation"), AiInvestigationSuggestionDto.class)
                : inferInvestigationMetadata(req.getInstructions(), categoryHint, TemplateType.MULTI_PARAMETER);
        JsonNode tplNode = root.has("template") ? root.get("template") : root;
        TemplateVersionDto tpl = objectMapper.treeToValue(tplNode, TemplateVersionDto.class);
        List<String> warnings = new ArrayList<>();
        if (tplNode.has("warnings") && tplNode.get("warnings").isArray()) {
            tplNode.get("warnings").forEach(w -> warnings.add(w.asText()));
        }
        return new OnboardingOutcome(provider, model, inv, tpl, warnings, null);
    }

    private OnboardingOutcome synthesizeBuiltInOnboarding(AiTemplateGenerationRequest req, String categoryHint, TemplateSourceDocument doc) {
        AiDraftOutcome draftOutcome = doc != null
                ? parseUploadedDocumentDeterministically(req, doc)
                : synthesizeClinicalDraft(req);
        AiInvestigationSuggestionDto inv = inferInvestigationMetadata(
                req.getInstructions(),
                categoryHint,
                draftOutcome.draft().getTemplateType()
        );
        return new OnboardingOutcome(
                draftOutcome.provider(),
                draftOutcome.model(),
                inv,
                draftOutcome.draft(),
                draftOutcome.warnings(),
                draftOutcome.extractedSummary()
        );
    }

    private AiInvestigationSuggestionDto inferInvestigationMetadata(String prompt, String categoryHint, TemplateType layout) {
        String p = prompt != null ? prompt.trim() : "Investigation";
        String low = p.toLowerCase(Locale.ROOT);
        if (low.contains("cbc") || low.contains("complete blood")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("CBC").name("Complete Blood Count (CBC)")
                    .categoryCode("HEMATOLOGY").categoryName("Hematology").subcategory("Routine Hematology")
                    .description("Comprehensive cellular blood assessment including Red Cell Indices, Total & Differential WBC, Platelets, and Smear review.")
                    .investigationType("PANEL").sampleType("Whole Blood (EDTA)").tubeName("Lavender EDTA (2 mL)").tubeColor("#8b5cf6")
                    .specimenRequirements("Mix gently by 8-10 inversions immediately after collection; process within 6 hours.")
                    .collectionInstructions("Standard venous draw; reject clotted or hemolyzed specimens.")
                    .processingMethodology("5-Part Automated Hematology Analyzer + Microscopy").turnaroundTime("2 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal("450"))
                    .build();
        }
        if (low.contains("rbc") || low.contains("red blood cell") || low.contains("erythrocyte")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("RBC_COUNT").name("Red Blood Cell (RBC) Count")
                    .categoryCode("HEMATOLOGY").categoryName("Hematology").subcategory("Erythrocyte Assay")
                    .description("Quantitative enumeration of circulating erythrocytes for evaluation of anemia, blood loss, and polycythemia.")
                    .investigationType("SINGLE").sampleType("Whole Blood (EDTA)").tubeName("Lavender EDTA (2 mL)").tubeColor("#8b5cf6")
                    .specimenRequirements("Minimum 1.5 mL whole blood in K2/K3 EDTA; avoid vigorous shaking.")
                    .collectionInstructions("Venous collection; invert gently 8 times.")
                    .processingMethodology("Automated Electrical Impedance / Optical Flow Cytometry").turnaroundTime("2 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal("220"))
                    .build();
        }
        if (low.contains("thyroid") || low.contains("tsh") || low.contains("tft")) {
            boolean singleTsh = "tsh".equals(low.trim());
            return AiInvestigationSuggestionDto.builder()
                    .code(singleTsh ? "TSH" : "THYROID_PROFILE")
                    .name(singleTsh ? "Thyroid Stimulating Hormone (TSH)" : "Thyroid Function Profile (T3, T4, TSH)")
                    .categoryCode("IMMUNOLOGY").categoryName("Immunology").subcategory("Endocrinology")
                    .description("Quantitative endocrine assessment of pituitary-thyroid axis function.")
                    .investigationType(singleTsh ? "SINGLE" : "PANEL")
                    .sampleType("Serum").tubeName("Gold/Yellow SST (3.5 mL)").tubeColor("#eab308")
                    .specimenRequirements("Minimum 1.0 mL clear serum; centrifuge after clot retraction.")
                    .collectionInstructions("Morning draw preferred; record thyroid medications on requisition.")
                    .processingMethodology("Chemiluminescence Immunoassay (CLIA)").turnaroundTime("4 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal(singleTsh ? "350" : "750"))
                    .build();
        }
        if (low.contains("lipid") || low.contains("cholesterol")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("LIPID_PROFILE").name("Lipid Profile")
                    .categoryCode("BIOCHEMISTRY").categoryName("Biochemistry").subcategory("Cardiometabolic")
                    .description("Fasting serum lipid panel measuring Total Cholesterol, Triglycerides, HDL, and calculated LDL.")
                    .investigationType("PANEL").sampleType("Serum").tubeName("Gold/Yellow SST (3.5 mL)").tubeColor("#eab308")
                    .specimenRequirements("1.5 mL non-hemolyzed serum.")
                    .collectionInstructions("9-12 hours overnight fasting recommended (water permitted).")
                    .processingMethodology("Enzymatic Colorimetric Photometry").turnaroundTime("4 Hours")
                    .fastingRequired(true).suggestedStandardPrice(new BigDecimal("600"))
                    .build();
        }
        if (low.contains("kft") || low.contains("renal") || low.contains("kidney")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("KFT").name("Kidney Function Test (KFT / RFT)")
                    .categoryCode("BIOCHEMISTRY").categoryName("Biochemistry").subcategory("Renal Panel")
                    .description("Renal biochemistry & electrolyte assessment including Urea, Creatinine, Uric Acid, Sodium, and Potassium.")
                    .investigationType("PANEL").sampleType("Serum").tubeName("Gold/Yellow SST (3.5 mL)").tubeColor("#eab308")
                    .specimenRequirements("1.5 mL serum; separate from cells within 2 hours to avoid spurious hyperkalemia.")
                    .collectionInstructions("Avoid tourniquet stasis during venipuncture.")
                    .processingMethodology("Automated Clinical Chemistry & ISE").turnaroundTime("4 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal("650"))
                    .build();
        }
        if (low.contains("liver") || low.contains("lft")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("LFT").name("Liver Function Test (LFT)")
                    .categoryCode("BIOCHEMISTRY").categoryName("Biochemistry").subcategory("Hepatic Panel")
                    .description("Composite hepatobiliary enzyme, bilirubin, and serum protein panel.")
                    .investigationType("PANEL").sampleType("Serum").tubeName("Gold/Yellow SST (3.5 mL)").tubeColor("#eab308")
                    .specimenRequirements("1.5 mL serum; protect from bright light to prevent bilirubin degradation.")
                    .collectionInstructions("Avoid hemolysis.")
                    .processingMethodology("Automated UV-Kinetic & Diazo Photometry").turnaroundTime("4 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal("700"))
                    .build();
        }
        if (low.contains("urine")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("URINE_ROUTINE").name("Urine Routine & Microscopy")
                    .categoryCode("CLINICAL_PATHOLOGY").categoryName("Clinical Pathology").subcategory("Urinalysis")
                    .description("Physical, chemical dipstick, and microscopic sediment examination of urine.")
                    .investigationType("SINGLE").sampleType("Mid-stream Urine").tubeName("Sterile Wide-Mouth Urine Container (30 mL)").tubeColor("#f59e0b")
                    .specimenRequirements("Minimum 10 mL fresh first-morning or mid-stream clean-catch urine.")
                    .collectionInstructions("Deliver to lab within 1 hour of collection or refrigerate at 2-8°C.")
                    .processingMethodology("Reflectance Photometry Dipstick & Brightfield Microscopy").turnaroundTime("2 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal("180"))
                    .build();
        }
        if (low.contains("culture") || low.contains("sensitivity")) {
            return AiInvestigationSuggestionDto.builder()
                    .code("CULTURE_AST").name(capitalizeWords(p))
                    .categoryCode("MICROBIOLOGY").categoryName("Microbiology").subcategory("Bacteriology")
                    .description("Aerobic culture incubation, pathogen identification, and antimicrobial susceptibility testing.")
                    .investigationType("SINGLE").sampleType("Sterile Clinical Specimen").tubeName("Sterile Culture Bottle / Container").tubeColor("#ef4444")
                    .specimenRequirements("Collect under strict asepsis prior to initiating antibiotic therapy.")
                    .collectionInstructions("Disinfect venipuncture/collection site thoroughly; transport promptly at ambient temperature.")
                    .processingMethodology("Automated Blood/Culture Incubation & Kirby-Bauer / MIC AST").turnaroundTime("48-72 Hours")
                    .fastingRequired(false).suggestedStandardPrice(new BigDecimal("950"))
                    .build();
        }
        String code = toCode(p, 1);
        boolean isPanel = layout == TemplateType.MULTI_PARAMETER;
        return AiInvestigationSuggestionDto.builder()
                .code(code)
                .name(capitalizeWords(p))
                .categoryCode(categoryHint != null && !categoryHint.isBlank() ? toCode(categoryHint, 1) : "BIOCHEMISTRY")
                .categoryName(categoryHint != null && !categoryHint.isBlank() ? categoryHint : "Biochemistry")
                .subcategory("Laboratory Assay")
                .description("AI-assisted configuration for " + capitalizeWords(p) + ". Verify specimen rules and biological ranges prior to clinical release.")
                .investigationType(isPanel ? "PANEL" : "SINGLE")
                .sampleType("Serum")
                .tubeName("Gold/Yellow SST (3.5 mL)")
                .tubeColor("#eab308")
                .specimenRequirements("Minimum 1.0 mL serum; transport at 2-8°C if delayed.")
                .collectionInstructions("Standard sterile venipuncture.")
                .processingMethodology("Automated Laboratory Analyzer")
                .turnaroundTime("4 Hours")
                .fastingRequired(false)
                .suggestedStandardPrice(new BigDecimal("400"))
                .build();
    }

    public record OnboardingOutcome(
            String provider,
            String model,
            AiInvestigationSuggestionDto investigation,
            TemplateVersionDto template,
            List<String> warnings,
            AiExtractedSummaryDto extractedSummary
    ) {}

    @Transactional(readOnly = true)
    public List<AiTemplateGenerationResponse> listHistory(Long tenantId, String scope, Long targetInvestigationId) {
        List<AiTemplateGenerationRequest> reqs;
        if (targetInvestigationId != null) {
            reqs = tenantId == null
                    ? requestRepository.findTop25ByTenantIdIsNullAndTargetScopeAndTargetInvestigationIdOrderByCreatedAtDesc(scope, targetInvestigationId)
                    : requestRepository.findTop25ByTenantIdAndTargetScopeAndTargetInvestigationIdOrderByCreatedAtDesc(tenantId, scope, targetInvestigationId);
        } else {
            reqs = tenantId == null
                    ? requestRepository.findTop25ByTenantIdIsNullOrderByCreatedAtDesc()
                    : requestRepository.findTop25ByTenantIdOrderByCreatedAtDesc(tenantId);
        }

        return reqs.stream().map(r -> AiTemplateGenerationResponse.builder()
                .requestId(r.getId())
                .mode(r.getMode())
                .status(r.getStatus())
                .modelProvider(r.getModelProvider())
                .modelName(r.getModelName())
                .durationMs(r.getDurationMs())
                .errorMessage(r.getErrorMessage())
                .createdAt(r.getCreatedAt())
                .build()).toList();
    }

    // ── External AI / Built-In Clinical Engine Execution ─────────────────────────

    protected AiDraftOutcome invokeConfiguredAiOrBuiltIn(AiTemplateGenerationRequest req, TemplateSourceDocument doc) throws Exception {
        String providerChoice = resolveProvider();

        if ("FAIL_SIMULATED".equals(providerChoice)) {
            throw new IllegalStateException("Configured AI provider is unreachable (simulated failure).");
        }

        boolean hasGemini = !resolveGeminiKey().isBlank();
        boolean hasOpenAi = !resolveOpenAiKey().isBlank();

        if (("GEMINI".equals(providerChoice) || ("AUTO".equals(providerChoice) && hasGemini)) && hasGemini) {
            try {
                AiDraftOutcome out = callGeminiApi(req, doc);
                if (aiKeyService != null) aiKeyService.recordSuccess();
                return out;
            } catch (Exception ex) {
                if (aiKeyService != null) aiKeyService.recordFailure(ex.getMessage());
                throw ex;
            }
        }
        if (("OPENAI".equals(providerChoice) || ("AUTO".equals(providerChoice) && hasOpenAi)) && hasOpenAi) {
            try {
                AiDraftOutcome out = callOpenAiApi(req, doc);
                if (aiKeyService != null) aiKeyService.recordSuccess();
                return out;
            } catch (Exception ex) {
                if (aiKeyService != null) aiKeyService.recordFailure(ex.getMessage());
                throw ex;
            }
        }

        // Built-in deterministic clinical analyzer & document table parser (never calls unconfigured endpoints)
        if (doc != null) {
            return parseUploadedDocumentDeterministically(req, doc);
        }
        return synthesizeClinicalDraft(req);
    }

    private AiDraftOutcome callGeminiApi(AiTemplateGenerationRequest req, TemplateSourceDocument doc) throws Exception {
        String gModel = resolveGeminiModel();
        String gKey = resolveGeminiKey();
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + gModel + ":generateContent?key=" + gKey;
        List<Map<String, Object>> parts = new ArrayList<>();
        parts.add(Map.of("text", buildSystemPrompt(req, doc)));

        if (doc != null && documentExtractor.isBinaryVisualFormat(doc.getOriginalFileName(), doc.getContentType())) {
            byte[] fileBytes = Files.readAllBytes(Paths.get(doc.getStoragePath()));
            parts.add(Map.of("inline_data", Map.of(
                    "mime_type", doc.getContentType() != null ? doc.getContentType() : "application/pdf",
                    "data", Base64.getEncoder().encodeToString(fileBytes)
            )));
        }

        Map<String, Object> body = Map.of(
                "contents", List.of(Map.of("parts", parts)),
                "generationConfig", Map.of(
                        "temperature", 0.2,
                        "response_mime_type", "application/json"
                )
        );

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        HttpRequest httpReq = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> resp = client.send(httpReq, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("Gemini API returned HTTP " + resp.statusCode());
        }

        JsonNode root = objectMapper.readTree(resp.body());
        String jsonText = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
        return parseAiJsonPayload(jsonText, "GEMINI", gModel, doc);
    }

    private AiDraftOutcome callOpenAiApi(AiTemplateGenerationRequest req, TemplateSourceDocument doc) throws Exception {
        String oModel = resolveOpenAiModel();
        String oKey = resolveOpenAiKey();
        String url = openaiBaseUrl.replaceAll("/+$", "") + "/chat/completions";
        Map<String, Object> body = Map.of(
                "model", oModel,
                "temperature", 0.2,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", "You are a senior Laboratory Information System architect returning strictly valid JSON matching the requested schema. Never approve unverified clinical reference ranges."),
                        Map.of("role", "user", "content", buildSystemPrompt(req, doc))
                )
        );

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        HttpRequest httpReq = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + oKey)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> resp = client.send(httpReq, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("OpenAI API returned HTTP " + resp.statusCode());
        }

        JsonNode root = objectMapper.readTree(resp.body());
        String jsonText = root.path("choices").path(0).path("message").path("content").asText("");
        return parseAiJsonPayload(jsonText, "OPENAI", oModel, doc);
    }

    private String buildSystemPrompt(AiTemplateGenerationRequest req, TemplateSourceDocument doc) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate a structured hospital laboratory investigation template draft as strict JSON.\n");
        sb.append("Investigation Name: ").append(req.getInvestigationName()).append('\n');
        if (req.getCategoryName() != null) sb.append("Category: ").append(req.getCategoryName()).append('\n');
        if (req.getInstructions() != null) sb.append("Administrator Instructions: ").append(req.getInstructions()).append('\n');
        if (doc != null && doc.getExtractedRawText() != null && !doc.getExtractedRawText().isBlank()) {
            sb.append("Uploaded Source Document (").append(doc.getOriginalFileName()).append(") Text:\n")
              .append(doc.getExtractedRawText()).append('\n');
        }
        sb.append("""
                Rules:
                1. Supported templateType: SINGLE_VALUE, MULTI_PARAMETER, QUALITATIVE, CULTURE_SENSITIVITY, STRUCTURED_OBSERVATION, NARRATIVE.
                2. Supported resultType: NUMERIC, WHOLE_NUMBER, DECIMAL, TEXT, DROPDOWN, SINGLE_SELECT, MULTI_SELECT, BOOLEAN, POSITIVE_NEGATIVE, REACTIVE_NON_REACTIVE, PRESENT_ABSENT, NORMAL_ABNORMAL, STRUCTURED_OBSERVATION, NARRATIVE, REPEATING_GROUP.
                3. Populate standard referenceRanges (with separate MALE, FEMALE, and PEDIATRIC or ALL entries whenever clinically distinct; valid ageGroup enum values: ALL, NEONATE, INFANT, PEDIATRIC, ADULT, GERIATRIC), criticalLow/criticalHigh panic limits, minPermitted/maxPermitted bounds, calculationFormula, and units for every numeric assay. All AI-populated ranges remain drafts requiring laboratory professional review before publishing.
                4. If reading an uploaded document, do NOT guess unreadable values; list uncertainties in missingOrAmbiguousItems.
                5. Output JSON keys:
                   templateName, templateType, headerNotes, footerNotes, warnings (array), missingOrAmbiguousItems (array),
                   parameters: [{ parameterCode, parameterName, description, sectionGroup, resultType, unit, decimalPrecision, minPermitted, maxPermitted, criticalLow, criticalHigh, mandatory, reportVisible, displayOrder, defaultValue, interpretationInstructions, calculationFormula, structureConfigJson, options:[{optionValue,optionLabel,abnormal,defaultSelected}], referenceRanges:[{gender,ageGroup,unit,lowValue,highValue,criticalLow,criticalHigh,qualitativeNormal,displayText}] }]
                """);
        return sb.toString();
    }

    AiDraftOutcome parseAiJsonPayload(String jsonText, String provider, String model, TemplateSourceDocument doc) throws Exception {
        if (jsonText == null || jsonText.isBlank()) {
            throw new InvalidStateTransitionException("AI service returned empty response text.");
        }
        String clean = jsonText.trim();
        if (clean.startsWith("```")) {
            clean = clean.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "");
        }
        JsonNode node = objectMapper.readTree(clean);
        TemplateVersionDto dto = objectMapper.treeToValue(node, TemplateVersionDto.class);
        List<String> warnings = new ArrayList<>();
        if (node.has("warnings") && node.get("warnings").isArray()) {
            node.get("warnings").forEach(w -> warnings.add(w.asText()));
        }
        List<String> missing = new ArrayList<>();
        if (node.has("missingOrAmbiguousItems") && node.get("missingOrAmbiguousItems").isArray()) {
            node.get("missingOrAmbiguousItems").forEach(w -> missing.add(w.asText()));
        }
        AiExtractedSummaryDto summary = doc == null ? null : AiExtractedSummaryDto.builder()
                .sourceDocumentId(doc.getId())
                .sourceDocumentName(doc.getOriginalFileName())
                .detectedInvestigationName(dto.getTemplateName())
                .missingOrAmbiguousItems(missing)
                .extractedParameters(buildPreviewRows(dto.getParameters()))
                .build();
        return new AiDraftOutcome(provider, model, dto, warnings, summary);
    }

    // ── Built-In Clinical Synthesizer & Document Parser Fallback ─────────────────

    private AiDraftOutcome parseUploadedDocumentDeterministically(AiTemplateGenerationRequest req, TemplateSourceDocument doc) {
        String raw = doc.getExtractedRawText() != null ? doc.getExtractedRawText() : "";
        List<String> missing = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        if (raw.isBlank()) {
            missing.add("Uploaded file '" + doc.getOriginalFileName()
                    + "' appears to be a scanned image or compressed binary PDF without extractable text, and no external multimodal Vision LLM key (GEMINI_API_KEY / OPENAI_API_KEY) is active.");
            warnings.add("Upload a text-based PDF, DOCX, CSV, TXT sample or configure GEMINI_API_KEY / OPENAI_API_KEY for full OCR extraction.");
            // Provide editable skeleton parameter so administrator can complete review cleanly rather than inventing fake rows
            TemplateVersionDto emptyNoticeDraft = TemplateVersionDto.builder()
                    .templateName(req.getInvestigationName() + " Template")
                    .templateType(TemplateType.MULTI_PARAMETER)
                    .changeDescription("Extracted skeleton from " + doc.getOriginalFileName())
                    .parameters(List.of(TemplateParameterDto.builder()
                            .parameterCode("PARAM_1")
                            .parameterName(req.getInvestigationName() + " Value")
                            .resultType(ParameterResultType.TEXT)
                            .mandatory(true)
                            .reportVisible(true)
                            .displayOrder(1)
                            .provenance(TemplateProvenance.DOCUMENT_EXTRACTED)
                            .sourceReference("Document: " + doc.getOriginalFileName())
                            .extractionWarning("OCR text unavailable — enter extracted parameters manually or enable multimodal AI provider.")
                            .build()))
                    .build();
            AiExtractedSummaryDto summary = AiExtractedSummaryDto.builder()
                    .sourceDocumentId(doc.getId())
                    .sourceDocumentName(doc.getOriginalFileName())
                    .detectedInvestigationName(req.getInvestigationName())
                    .extractedParameters(List.of())
                    .missingOrAmbiguousItems(missing)
                    .build();
            return new AiDraftOutcome("CURAMATRIX_DOC_EXTRACTOR", "rule-parser-v1", emptyNoticeDraft, warnings, summary);
        }

        List<TemplateParameterDto> params = new ArrayList<>();
        List<ExtractedParameterPreview> previews = new ArrayList<>();
        Set<String> sections = new LinkedHashSet<>();
        String currentSection = "General Parameters";
        int order = 0;

        for (String line : raw.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.length() < 3) continue;

            // Detect section heading (UPPERCASE or ends with colon without numbers)
            if ((trimmed.equals(trimmed.toUpperCase(Locale.ROOT)) && !trimmed.matches(".*\\d.*") && trimmed.length() < 48)
                    || (trimmed.endsWith(":") && trimmed.length() < 48)) {
                currentSection = trimmed.replace(":", "").trim();
                sections.add(currentSection);
                continue;
            }

            // Skip generic report headers
            String low = trimmed.toLowerCase(Locale.ROOT);
            if (low.startsWith("patient") || low.startsWith("uhid") || low.startsWith("doctor")
                    || low.startsWith("test name") || low.startsWith("parameter")) {
                continue;
            }

            String[] cols = trimmed.split("\\s*\\|\\s*|\\t|,| {2,}");
            String pName = cols[0].trim();
            if (pName.length() < 2 || pName.matches("^\\d+(\\.\\d+)?$")) {
                missing.add("Skipped ambiguous line: \"" + trimmed + "\"");
                continue;
            }

            order++;
            Matcher unitMatcher = UNIT_PATTERN.matcher(trimmed);
            String unit = unitMatcher.find() ? unitMatcher.group(1) : "";

            Matcher rangeMatcher = NUM_RANGE_PATTERN.matcher(trimmed);
            List<ReferenceRangeDto> extractedRanges = new ArrayList<>();
            ParameterResultType rType = ParameterResultType.NUMERIC;
            String rangeText = null;
            boolean ambiguous = false;
            String note = null;

            if (low.contains("positive/negative") || low.contains("negative") && !rangeMatcher.find()) {
                rType = ParameterResultType.POSITIVE_NEGATIVE;
                extractedRanges.add(ReferenceRangeDto.builder()
                        .ageGroup(RangeAgeGroup.ALL).qualitativeNormal("Negative").displayText("Negative")
                        .provenance(TemplateProvenance.DOCUMENT_EXTRACTED)
                        .sourceReference(doc.getOriginalFileName()).verifiedByProfessional(false).active(true).build());
                rangeText = "Negative";
            } else if (low.contains("reactive")) {
                rType = ParameterResultType.REACTIVE_NON_REACTIVE;
                rangeText = "Non-Reactive";
            } else if (low.contains("present/absent") || low.contains("absent")) {
                rType = ParameterResultType.PRESENT_ABSENT;
                rangeText = "Absent";
            } else {
                rangeMatcher.reset();
                if (rangeMatcher.find()) {
                    BigDecimal lo = new BigDecimal(rangeMatcher.group(1));
                    BigDecimal hi = new BigDecimal(rangeMatcher.group(2));
                    if (lo.compareTo(hi) <= 0) {
                        rangeText = lo.stripTrailingZeros().toPlainString() + " - " + hi.stripTrailingZeros().toPlainString()
                                + (unit.isBlank() ? "" : " " + unit);
                        extractedRanges.add(ReferenceRangeDto.builder()
                                .ageGroup(RangeAgeGroup.ALL)
                                .unit(unit)
                                .lowValue(lo)
                                .highValue(hi)
                                .displayText(rangeText)
                                .provenance(TemplateProvenance.DOCUMENT_EXTRACTED)
                                .sourceReference("Line extracted from " + doc.getOriginalFileName())
                                .verifiedByProfessional(false)
                                .verificationNotes("Extracted from source document — requires laboratory professional sign-off.")
                                .active(true)
                                .build());
                    } else {
                        ambiguous = true;
                        note = "Inverted numeric values detected; range withheld.";
                        missing.add("Ambiguous interval for '" + pName + "' in line: " + trimmed);
                    }
                } else {
                    if (unit.isBlank()) {
                        rType = ParameterResultType.TEXT;
                    }
                    ambiguous = true;
                    note = "Reference range not explicitly detected in source line.";
                    missing.add("Missing reference range for '" + pName + "' (not guessed).");
                }
            }

            params.add(TemplateParameterDto.builder()
                    .parameterCode(toCode(pName, order))
                    .parameterName(pName)
                    .sectionGroup(currentSection)
                    .resultType(rType)
                    .unit(unit)
                    .decimalPrecision(unit.equals("%") || rType == ParameterResultType.NUMERIC ? 1 : 2)
                    .mandatory(true)
                    .reportVisible(true)
                    .displayOrder(order)
                    .provenance(TemplateProvenance.DOCUMENT_EXTRACTED)
                    .sourceReference("Document: " + doc.getOriginalFileName())
                    .extractionWarning(note)
                    .referenceRanges(extractedRanges)
                    .build());

            previews.add(ExtractedParameterPreview.builder()
                    .parameterName(pName)
                    .unit(unit)
                    .extractedRangeText(rangeText)
                    .inferredResultType(rType.name())
                    .sectionGroup(currentSection)
                    .sourceLine(trimmed)
                    .ambiguous(ambiguous)
                    .note(note)
                    .build());
        }

        if (params.isEmpty()) {
            missing.add("No structured tabular parameters could be isolated automatically from '" + doc.getOriginalFileName() + "'.");
            params.add(TemplateParameterDto.builder()
                    .parameterCode("OBSERVATION_1")
                    .parameterName(req.getInvestigationName() + " Findings")
                    .resultType(ParameterResultType.NARRATIVE)
                    .mandatory(true)
                    .reportVisible(true)
                    .displayOrder(1)
                    .provenance(TemplateProvenance.DOCUMENT_EXTRACTED)
                    .sourceReference("Document: " + doc.getOriginalFileName())
                    .extractionWarning("Document did not match structured tabular rows; review raw document text.")
                    .build());
        }

        warnings.add("Extracted parameters & intervals preserve source attribution and require clinician review before publishing.");

        TemplateVersionDto draft = TemplateVersionDto.builder()
                .templateName(req.getInvestigationName() + " (Document Extracted)")
                .templateType(params.size() == 1 ? TemplateType.SINGLE_VALUE : TemplateType.MULTI_PARAMETER)
                .changeDescription("Extracted from " + doc.getOriginalFileName())
                .footerNotes("Source document: " + doc.getOriginalFileName() + " — validate all intervals before diagnostic release.")
                .parameters(params)
                .build();

        AiExtractedSummaryDto summary = AiExtractedSummaryDto.builder()
                .sourceDocumentId(doc.getId())
                .sourceDocumentName(doc.getOriginalFileName())
                .detectedInvestigationName(req.getInvestigationName())
                .detectedCategory(req.getCategoryName())
                .detectedSections(new ArrayList<>(sections))
                .extractedParameters(previews)
                .missingOrAmbiguousItems(missing)
                .build();

        return new AiDraftOutcome("CURAMATRIX_DOC_EXTRACTOR", "structured-doc-parser-v1", draft, warnings, summary);
    }

    private AiDraftOutcome synthesizeClinicalDraft(AiTemplateGenerationRequest req) {
        String nameLower = req.getInvestigationName().toLowerCase(Locale.ROOT);
        String instrLower = req.getInstructions() != null ? req.getInstructions().toLowerCase(Locale.ROOT) : "";
        List<TemplateParameterDto> params = new ArrayList<>();
        TemplateType layout = TemplateType.MULTI_PARAMETER;
        List<String> warnings = new ArrayList<>();
        warnings.add("AI-generated template suggestions are starting drafts, not validated clinical standards. Configure and verify laboratory reference intervals prior to publishing.");

        if (nameLower.contains("cbc") || nameLower.contains("complete blood")) {
            params.add(aiParamWithRanges("HB", "Hemoglobin", "Red Cell Indices", ParameterResultType.DECIMAL, "g/dL", 1, true, 1,
                    "AI-suggested biological interval — verify before publishing.",
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "g/dL", "13.0", "17.0", "7.0", "20.0", "13.0 - 17.0 g/dL"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "g/dL", "12.0", "15.5", "7.0", "20.0", "12.0 - 15.5 g/dL"),
                            aiRange(null, RangeAgeGroup.PEDIATRIC, "g/dL", "11.5", "15.5", "7.0", "20.0", "11.5 - 15.5 g/dL")
                    )));
            params.add(aiParamWithRanges("RBC", "RBC Count", "Red Cell Indices", ParameterResultType.DECIMAL, "10^6/uL", 2, true, 2,
                    "AI-suggested biological interval — verify before publishing.",
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "10^6/uL", "4.5", "5.9", "2.0", "8.0", "4.5 - 5.9 x10^6/uL"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "10^6/uL", "4.1", "5.1", "2.0", "8.0", "4.1 - 5.1 x10^6/uL"),
                            aiRange(null, RangeAgeGroup.PEDIATRIC, "10^6/uL", "4.0", "5.2", "2.0", "8.0", "4.0 - 5.2 x10^6/uL")
                    )));
            params.add(aiParamWithRanges("HCT", "Hematocrit (PCV)", "Red Cell Indices", ParameterResultType.DECIMAL, "%", 1, true, 3, null,
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "%", "40.0", "50.0", "20.0", "65.0", "40 - 50 %"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "%", "36.0", "44.0", "20.0", "65.0", "36 - 44 %")
                    )));
            params.add(aiParamWithRanges("MCV", "Mean Corpuscular Volume (MCV)", "Red Cell Indices", ParameterResultType.DECIMAL, "fL", 1, true, 4, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "fL", "80.0", "100.0", null, null, "80 - 100 fL"))));
            params.add(aiParamWithRanges("MCH", "MCH", "Red Cell Indices", ParameterResultType.DECIMAL, "pg", 1, true, 5, "Calculated: (HB * 10) / RBC",
                    List.of(aiRange(null, RangeAgeGroup.ALL, "pg", "27.0", "32.0", null, null, "27 - 32 pg"))));
            params.get(params.size() - 1).setCalculationFormula("(HB * 10) / RBC");
            params.add(aiParamWithRanges("MCHC", "MCHC", "Red Cell Indices", ParameterResultType.DECIMAL, "g/dL", 1, true, 6, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "g/dL", "32.0", "36.0", null, null, "32 - 36 g/dL"))));
            TemplateParameterDto wbcParam = aiParamWithRanges("WBC", "Total WBC Count", "Leukocytes", ParameterResultType.WHOLE_NUMBER, "cells/uL", 0, true, 7,
                    "Verify critical panic low/high limits",
                    List.of(
                            aiRange(null, RangeAgeGroup.ADULT, "cells/uL", "4000", "11000", "1500", "30000", "4,000 - 11,000 cells/uL"),
                            aiRange(null, RangeAgeGroup.PEDIATRIC, "cells/uL", "5000", "14500", "1500", "30000", "5,000 - 14,500 cells/uL")
                    ));
            wbcParam.setCriticalLow(new BigDecimal("1500"));
            wbcParam.setCriticalHigh(new BigDecimal("30000"));
            params.add(wbcParam);
            params.add(aiParamWithRanges("NEUT", "Neutrophils", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, 8, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "%", "40", "75", null, null, "40 - 75 %"))));
            params.add(aiParamWithRanges("LYMPH", "Lymphocytes", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, 9, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "%", "20", "45", null, null, "20 - 45 %"))));
            params.add(aiParamWithRanges("MONO", "Monocytes", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, 10, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "%", "2", "10", null, null, "2 - 10 %"))));
            params.add(aiParamWithRanges("EOS", "Eosinophils", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, 11, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "%", "1", "6", null, null, "1 - 6 %"))));
            params.add(aiParamWithRanges("BASO", "Basophils", "Differential Count", ParameterResultType.DECIMAL, "%", 1, false, 12, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "%", "0", "2", null, null, "0 - 2 %"))));
            TemplateParameterDto pltParam = aiParamWithRanges("PLT", "Platelet Count", "Platelets", ParameterResultType.WHOLE_NUMBER, "10^3/uL", 0, true, 13,
                    "Verify critical thrombocytopenia threshold",
                    List.of(aiRange(null, RangeAgeGroup.ALL, "10^3/uL", "150", "450", "20", "1000", "150 - 450 x10^3/uL")));
            pltParam.setCriticalLow(new BigDecimal("20"));
            pltParam.setCriticalHigh(new BigDecimal("1000"));
            params.add(pltParam);
            params.add(aiParam("SMEAR_NOTE", "Peripheral Smear Morphology", "Microscopy", ParameterResultType.NARRATIVE, "", 0, false, 14, null));
        } else if (nameLower.contains("rbc") || nameLower.contains("red blood cell") || nameLower.contains("erythrocyte")) {
            layout = TemplateType.SINGLE_VALUE;
            TemplateParameterDto rbc = aiParamWithRanges("RBC_COUNT", "Red Blood Cell (RBC) Count", "Hematology Assay",
                    ParameterResultType.DECIMAL, "10^6/uL", 2, true, 1,
                    "AI-suggested Male, Female, and Pediatric intervals — verify against analyzer kit insert.",
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "10^6/uL", "4.5", "5.9", "2.0", "8.0", "4.5 - 5.9 x10^6/uL"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "10^6/uL", "4.1", "5.1", "2.0", "8.0", "4.1 - 5.1 x10^6/uL"),
                            aiRange(null, RangeAgeGroup.PEDIATRIC, "10^6/uL", "4.0", "5.2", "2.0", "8.0", "4.0 - 5.2 x10^6/uL"),
                            aiRange(null, RangeAgeGroup.NEONATE, "10^6/uL", "4.8", "7.1", "2.5", "8.5", "4.8 - 7.1 x10^6/uL")
                    ));
            rbc.setMinPermitted(new BigDecimal("0.5"));
            rbc.setMaxPermitted(new BigDecimal("12.0"));
            rbc.setCriticalLow(new BigDecimal("2.0"));
            rbc.setCriticalHigh(new BigDecimal("8.0"));
            rbc.setInterpretationInstructions("Low RBC suggests anemia, acute hemorrhage, or marrow suppression; elevated levels occur in polycythemia or dehydration.");
            params.add(rbc);
        } else if (nameLower.contains("thyroid") || nameLower.contains("tsh") || nameLower.contains("tft")) {
            params.add(aiParamWithRanges("TSH", "Thyroid Stimulating Hormone (TSH)", "Thyroid Panel", ParameterResultType.DECIMAL, "uIU/mL", 2, true, 1,
                    "Verify assay-specific chemiluminescence reference intervals.",
                    List.of(
                            aiRange(null, RangeAgeGroup.ADULT, "uIU/mL", "0.40", "4.20", "0.05", "50.0", "0.40 - 4.20 uIU/mL"),
                            aiRange(null, RangeAgeGroup.PEDIATRIC, "uIU/mL", "0.70", "6.40", "0.05", "50.0", "0.70 - 6.40 uIU/mL")
                    )));
            if (!nameLower.equals("tsh")) {
                params.add(aiParamWithRanges("FT3", "Free Triiodothyronine (Free T3)", "Thyroid Panel", ParameterResultType.DECIMAL, "pg/mL", 2, true, 2, null,
                        List.of(aiRange(null, RangeAgeGroup.ALL, "pg/mL", "2.3", "4.2", null, null, "2.3 - 4.2 pg/mL"))));
                params.add(aiParamWithRanges("FT4", "Free Thyroxine (Free T4)", "Thyroid Panel", ParameterResultType.DECIMAL, "ng/dL", 2, true, 3, null,
                        List.of(aiRange(null, RangeAgeGroup.ALL, "ng/dL", "0.89", "1.76", null, null, "0.89 - 1.76 ng/dL"))));
            }
        } else if (nameLower.contains("lipid") || nameLower.contains("cholesterol")) {
            params.add(aiParamWithRanges("TC", "Total Cholesterol", "Lipid Profile", ParameterResultType.DECIMAL, "mg/dL", 1, true, 1, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "mg/dL", "0", "200", null, "400", "Desirable < 200 mg/dL"))));
            params.add(aiParamWithRanges("TG", "Triglycerides", "Lipid Profile", ParameterResultType.DECIMAL, "mg/dL", 1, true, 2, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "mg/dL", "0", "150", null, "1000", "Normal < 150 mg/dL"))));
            params.add(aiParamWithRanges("HDL", "HDL Cholesterol", "Lipid Profile", ParameterResultType.DECIMAL, "mg/dL", 1, true, 3, null,
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "mg/dL", "40", "60", null, null, "> 40 mg/dL"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "mg/dL", "50", "65", null, null, "> 50 mg/dL")
                    )));
            TemplateParameterDto ldl = aiParamWithRanges("LDL", "LDL Cholesterol", "Lipid Profile", ParameterResultType.DECIMAL, "mg/dL", 1, true, 4, "Friedewald: TC - HDL - (TG / 5)",
                    List.of(aiRange(null, RangeAgeGroup.ALL, "mg/dL", "0", "100", null, null, "Optimal < 100 mg/dL")));
            ldl.setCalculationFormula("TC - HDL - (TG / 5)");
            params.add(ldl);
        } else if (nameLower.contains("kft") || nameLower.contains("renal") || nameLower.contains("kidney")) {
            params.add(aiParamWithRanges("UREA", "Blood Urea", "Renal Panel", ParameterResultType.DECIMAL, "mg/dL", 1, true, 1, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "mg/dL", "15", "40", null, "150", "15 - 40 mg/dL"))));
            params.add(aiParamWithRanges("CREAT", "Serum Creatinine", "Renal Panel", ParameterResultType.DECIMAL, "mg/dL", 2, true, 2, null,
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "mg/dL", "0.7", "1.3", null, "5.0", "0.7 - 1.3 mg/dL"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "mg/dL", "0.6", "1.1", null, "5.0", "0.6 - 1.1 mg/dL")
                    )));
            params.add(aiParamWithRanges("URIC", "Serum Uric Acid", "Renal Panel", ParameterResultType.DECIMAL, "mg/dL", 1, true, 3, null,
                    List.of(
                            aiRange(Gender.MALE, RangeAgeGroup.ADULT, "mg/dL", "3.5", "7.2", null, null, "3.5 - 7.2 mg/dL"),
                            aiRange(Gender.FEMALE, RangeAgeGroup.ADULT, "mg/dL", "2.6", "6.0", null, null, "2.6 - 6.0 mg/dL")
                    )));
            params.add(aiParamWithRanges("NA", "Serum Sodium", "Electrolytes", ParameterResultType.DECIMAL, "mEq/L", 1, true, 4, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "mEq/L", "136", "145", "120", "160", "136 - 145 mEq/L"))));
            params.add(aiParamWithRanges("K", "Serum Potassium", "Electrolytes", ParameterResultType.DECIMAL, "mEq/L", 2, true, 5, null,
                    List.of(aiRange(null, RangeAgeGroup.ALL, "mEq/L", "3.5", "5.1", "2.5", "6.5", "3.5 - 5.1 mEq/L"))));
        } else if (nameLower.contains("urine")) {
            layout = TemplateType.QUALITATIVE;
            TemplateParameterDto color = aiParam("U_COLOR", "Urine Color", "Physical Examination", ParameterResultType.DROPDOWN, "", 0, true, 1, null);
            color.setOptions(List.of(
                    ParameterOptionDto.builder().optionValue("Pale Yellow").optionLabel("Pale Yellow").abnormal(false).defaultSelected(true).displayOrder(1).build(),
                    ParameterOptionDto.builder().optionValue("Dark Yellow").optionLabel("Dark Yellow").abnormal(true).displayOrder(2).build(),
                    ParameterOptionDto.builder().optionValue("Reddish").optionLabel("Reddish").abnormal(true).displayOrder(3).build()
            ));
            params.add(color);
            params.add(aiParam("U_PH", "Reaction (pH)", "Chemical Examination", ParameterResultType.DECIMAL, "pH", 1, true, 2, null));
            params.add(aiParam("U_SG", "Specific Gravity", "Chemical Examination", ParameterResultType.DECIMAL, "", 3, true, 3, null));
            params.add(aiParam("U_PROT", "Urine Protein / Albumin", "Chemical Examination", ParameterResultType.PRESENT_ABSENT, "", 0, true, 4, null));
            params.add(aiParam("U_SUGAR", "Urine Glucose", "Chemical Examination", ParameterResultType.PRESENT_ABSENT, "", 0, true, 5, null));
            params.add(aiParam("U_KET", "Ketone Bodies", "Chemical Examination", ParameterResultType.POSITIVE_NEGATIVE, "", 0, false, 6, null));
            params.add(aiParam("U_PUS", "Pus Cells", "Microscopic Examination", ParameterResultType.TEXT, "/HPF", 0, true, 7, null));
            params.add(aiParam("U_MICRO", "Microscopic Observations", "Microscopic Examination", ParameterResultType.NARRATIVE, "", 0, false, 8, null));
        } else if (nameLower.contains("culture") || nameLower.contains("sensitivity")) {
            layout = TemplateType.CULTURE_SENSITIVITY;
            params.add(aiParam("SPECIMEN_SRC", "Specimen Received", "Pre-Analytical", ParameterResultType.TEXT, "", 0, true, 1, null));
            params.add(aiParam("GRAM_STAIN", "Direct Gram Stain", "Bacteriology", ParameterResultType.STRUCTURED_OBSERVATION, "", 0, true, 2, null));
            TemplateParameterDto growth = aiParam("CULTURE_GROWTH", "Growth Status", "Culture Result", ParameterResultType.SINGLE_SELECT, "", 0, true, 3, null);
            growth.setOptions(List.of(
                    ParameterOptionDto.builder().optionValue("No growth after 48h").optionLabel("No growth after 48h").abnormal(false).defaultSelected(true).displayOrder(1).build(),
                    ParameterOptionDto.builder().optionValue("Pathogen isolated").optionLabel("Pathogen isolated").abnormal(true).displayOrder(2).build()
            ));
            params.add(growth);
            TemplateParameterDto ast = aiParam("ANTIBIOGRAM", "Organism & Antimicrobial Sensitivity", "Antibiogram", ParameterResultType.REPEATING_GROUP, "", 0, false, 4, null);
            ast.setStructureConfigJson("[{\"key\":\"organism\",\"label\":\"Organism\",\"type\":\"text\"},{\"key\":\"antibiotic\",\"label\":\"Antibiotic\",\"type\":\"text\"},{\"key\":\"mic\",\"label\":\"MIC / Zone\",\"type\":\"text\"},{\"key\":\"sensitivity\",\"label\":\"Interpretation\",\"type\":\"select\",\"options\":[\"S - Sensitive\",\"I - Intermediate\",\"R - Resistant\"]}]");
            params.add(ast);
            params.add(aiParam("MICRO_NOTE", "Microbiologist Comments", "Clinical Sign-off", ParameterResultType.NARRATIVE, "", 0, false, 5, null));
        } else if (nameLower.contains("glucose") || nameLower.contains("hba1c") || nameLower.contains("hemoglobin") && !nameLower.contains("complete")) {
            layout = TemplateType.SINGLE_VALUE;
            String unit = nameLower.contains("hba1c") ? "%" : (nameLower.contains("hemoglobin") ? "g/dL" : "mg/dL");
            params.add(aiParam("PRIMARY_VAL", req.getInvestigationName(), "Primary Assay", ParameterResultType.DECIMAL, unit, 1, true, 1, "Configure lab-validated reference thresholds"));
        } else if (nameLower.contains("liver") || nameLower.contains("lft")) {
            params.add(aiParam("TBIL", "Total Bilirubin", "Bilirubin Profile", ParameterResultType.DECIMAL, "mg/dL", 2, true, 1, null));
            params.add(aiParam("DBIL", "Direct Bilirubin", "Bilirubin Profile", ParameterResultType.DECIMAL, "mg/dL", 2, true, 2, null));
            params.add(aiParam("ALT", "ALT (SGPT)", "Hepatic Enzymes", ParameterResultType.DECIMAL, "U/L", 1, true, 3, null));
            params.add(aiParam("AST", "AST (SGOT)", "Hepatic Enzymes", ParameterResultType.DECIMAL, "U/L", 1, true, 4, null));
            params.add(aiParam("ALP", "Alkaline Phosphatase (ALP)", "Hepatic Enzymes", ParameterResultType.WHOLE_NUMBER, "U/L", 0, true, 5, null));
            params.add(aiParam("ALB", "Serum Albumin", "Proteins", ParameterResultType.DECIMAL, "g/dL", 1, true, 6, null));
            params.add(aiParam("TPROT", "Total Protein", "Proteins", ParameterResultType.DECIMAL, "g/dL", 1, true, 7, null));
        } else {
            // General structured synthesis respecting qualitative/multi-select instructions
            ParameterResultType inferred = instrLower.contains("qualitative") ? ParameterResultType.POSITIVE_NEGATIVE
                    : instrLower.contains("narrative") ? ParameterResultType.NARRATIVE
                    : ParameterResultType.NUMERIC;
            if (inferred == ParameterResultType.NARRATIVE) layout = TemplateType.NARRATIVE;
            params.add(aiParam("RESULT_MAIN", req.getInvestigationName() + " Result", "Primary Findings", inferred, "", 2, true, 1, "Review unit and clinical reference interval"));
            params.add(aiParam("INTERP", "Clinical Interpretation", "Comments", ParameterResultType.NARRATIVE, "", 0, false, 2, null));
        }

        TemplateVersionDto draft = TemplateVersionDto.builder()
                .templateName(req.getInvestigationName() + " (AI Suggested)")
                .templateType(layout)
                .changeDescription("AI-generated draft requiring review & clinical verification")
                .footerNotes("Draft generated by Clinical AI Assistant. Verify all units, critical alerts, and biological intervals before publishing.")
                .parameters(params)
                .build();

        return new AiDraftOutcome("CURAMATRIX_CLINICAL_ENGINE", "clinical-schema-v1", draft, warnings, null);
    }

    private AiTemplateRefineResponse computeRefinementDiff(TemplateVersionDto current, String instruction, TemplateSourceDocument doc) throws Exception {
        String providerChoice = resolveProvider();
        boolean hasGemini = !resolveGeminiKey().isBlank() && ("AUTO".equals(providerChoice) || "GEMINI".equals(providerChoice));
        boolean hasOpenAi = !resolveOpenAiKey().isBlank() && ("AUTO".equals(providerChoice) || "OPENAI".equals(providerChoice));

        if (hasGemini || hasOpenAi) {
            try {
                AiTemplateRefineResponse r = callLlmForRefinement(current, instruction, doc, hasGemini);
                if (aiKeyService != null) aiKeyService.recordSuccess();
                return r;
            } catch (Exception ex) {
                if (aiKeyService != null) aiKeyService.recordFailure(ex.getMessage());
                throw ex;
            }
        }

        // Deterministic instruction engine computing safe non-destructive changes
        String lower = instruction.toLowerCase(Locale.ROOT);
        List<TemplateParameterDto> existing = current.getParameters() != null ? current.getParameters() : List.of();
        List<AiRefinementChangeItem> changes = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String suggestedLayout = current.getTemplateType() != null ? current.getTemplateType().name() : TemplateType.MULTI_PARAMETER.name();

        if (lower.contains("cbc") || lower.contains("differential")) {
            Set<String> existingCodes = new HashSet<>();
            existing.forEach(p -> existingCodes.add(p.getParameterCode() != null ? p.getParameterCode().toUpperCase() : ""));
            List<TemplateParameterDto> cbcAddons = List.of(
                    aiParam("NEUT", "Neutrophils", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, existing.size() + 1, null),
                    aiParam("LYMPH", "Lymphocytes", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, existing.size() + 2, null),
                    aiParam("MONO", "Monocytes", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, existing.size() + 3, null),
                    aiParam("EOS", "Eosinophils", "Differential Count", ParameterResultType.DECIMAL, "%", 1, true, existing.size() + 4, null),
                    aiParam("BASO", "Basophils", "Differential Count", ParameterResultType.DECIMAL, "%", 1, false, existing.size() + 5, null)
            );
            for (TemplateParameterDto addon : cbcAddons) {
                if (!existingCodes.contains(addon.getParameterCode())) {
                    changes.add(AiRefinementChangeItem.builder()
                            .changeId("add-" + addon.getParameterCode())
                            .changeType("ADD")
                            .parameterCode(addon.getParameterCode())
                            .parameterName(addon.getParameterName())
                            .summary("Add '" + addon.getParameterName() + "' to group '" + addon.getSectionGroup() + "'")
                            .afterParam(addon)
                            .build());
                }
            }
        }

        if (lower.contains("group") || lower.contains("organize") || lower.contains("section")) {
            for (TemplateParameterDto p : existing) {
                if (p.getSectionGroup() == null || p.getSectionGroup().isBlank()) {
                    String n = p.getParameterName().toLowerCase(Locale.ROOT);
                    String inferredGroup = (n.contains("neut") || n.contains("lymph") || n.contains("mono") || n.contains("eos") || n.contains("baso"))
                            ? "Differential Count"
                            : (n.contains("hb") || n.contains("rbc") || n.contains("mcv") || n.contains("hct"))
                            ? "Red Cell Indices"
                            : "Clinical Parameters";
                    TemplateParameterDto modified = cloneDto(p);
                    modified.setSectionGroup(inferredGroup);
                    changes.add(AiRefinementChangeItem.builder()
                            .changeId("mod-grp-" + p.getParameterCode())
                            .changeType("MODIFY")
                            .parameterCode(p.getParameterCode())
                            .parameterName(p.getParameterName())
                            .summary("Assign section group '" + inferredGroup + "' while preserving manual settings")
                            .beforeParam(p)
                            .afterParam(modified)
                            .build());
                }
            }
        }

        if (lower.contains("dropdown")) {
            for (TemplateParameterDto p : existing) {
                if (lower.contains(p.getParameterName().toLowerCase(Locale.ROOT))
                        || lower.contains(p.getParameterCode().toLowerCase(Locale.ROOT))
                        || existing.size() == 1) {
                    TemplateParameterDto modified = cloneDto(p);
                    modified.setResultType(ParameterResultType.DROPDOWN);
                    if (modified.getOptions() == null || modified.getOptions().isEmpty()) {
                        modified.setOptions(List.of(
                                ParameterOptionDto.builder().optionValue("Normal").optionLabel("Normal").abnormal(false).defaultSelected(true).displayOrder(1).build(),
                                ParameterOptionDto.builder().optionValue("Abnormal").optionLabel("Abnormal").abnormal(true).displayOrder(2).build()
                        ));
                    }
                    changes.add(AiRefinementChangeItem.builder()
                            .changeId("mod-dd-" + p.getParameterCode())
                            .changeType("MODIFY")
                            .parameterCode(p.getParameterCode())
                            .parameterName(p.getParameterName())
                            .summary("Convert '" + p.getParameterName() + "' to DROPDOWN selection with Normal/Abnormal defaults")
                            .beforeParam(p)
                            .afterParam(modified)
                            .build());
                }
            }
        }

        if (doc != null && lower.contains("compare")) {
            AiDraftOutcome docParsed = parseUploadedDocumentDeterministically(
                    AiTemplateGenerationRequest.builder().investigationName(current.getTemplateName()).build(), doc);
            Set<String> curNames = new HashSet<>();
            existing.forEach(p -> curNames.add(p.getParameterName().trim().toLowerCase(Locale.ROOT)));
            for (TemplateParameterDto dp : docParsed.draft().getParameters()) {
                if (!curNames.contains(dp.getParameterName().trim().toLowerCase(Locale.ROOT))) {
                    changes.add(AiRefinementChangeItem.builder()
                            .changeId("cmp-add-" + dp.getParameterCode())
                            .changeType("ADD")
                            .parameterCode(dp.getParameterCode())
                            .parameterName(dp.getParameterName())
                            .summary("Found in document '" + doc.getOriginalFileName() + "' but missing from current draft")
                            .afterParam(dp)
                            .build());
                }
            }
        }

        if (lower.contains("layout") || lower.contains("culture")) {
            if (lower.contains("culture")) suggestedLayout = TemplateType.CULTURE_SENSITIVITY.name();
            else if (existing.size() > 1) suggestedLayout = TemplateType.MULTI_PARAMETER.name();
        }

        if (changes.isEmpty() && !lower.contains("layout")) {
            // Propose adding a requested custom parameter cleanly without touching manual fields
            String cleanLabel = instruction.replaceAll("(?i)^(add|include|create)\\s+", "").trim();
            if (cleanLabel.length() > 60) cleanLabel = cleanLabel.substring(0, 60);
            TemplateParameterDto newParam = aiParam(
                    toCode(cleanLabel, existing.size() + 1),
                    capitalizeWords(cleanLabel),
                    "Added via Assistant",
                    ParameterResultType.NUMERIC,
                    "",
                    2,
                    false,
                    existing.size() + 1,
                    "Configure unit and verified reference range"
            );
            changes.add(AiRefinementChangeItem.builder()
                    .changeId("add-custom-" + newParam.getParameterCode())
                    .changeType("ADD")
                    .parameterCode(newParam.getParameterCode())
                    .parameterName(newParam.getParameterName())
                    .summary("Proposed addition from instruction: \"" + instruction + "\"")
                    .afterParam(newParam)
                    .build());
        }

        warnings.add("Review proposed diff below. Untouched manual parameters and reference intervals will remain unchanged.");

        return AiTemplateRefineResponse.builder()
                .modelProvider("CURAMATRIX_CLINICAL_ENGINE")
                .modelName("diff-assistant-v1")
                .instruction(instruction)
                .suggestedLayout(suggestedLayout)
                .summary("Proposed " + changes.size() + " non-destructive change(s) based on your instruction.")
                .warnings(warnings)
                .changes(changes)
                .build();
    }

    private AiTemplateRefineResponse callLlmForRefinement(TemplateVersionDto current, String instruction, TemplateSourceDocument doc, boolean useGemini) throws Exception {
        String prompt = "You are assisting with modifying a laboratory template draft WITHOUT overwriting untouched manual parameters.\n"
                + "Current Draft JSON: " + objectMapper.writeValueAsString(current) + "\n"
                + (doc != null && doc.getExtractedRawText() != null ? "Reference Document Text:\n" + doc.getExtractedRawText() + "\n" : "")
                + "Administrator Instruction: " + instruction + "\n"
                + "Return strict JSON with keys: suggestedLayout, summary, warnings (string[]), changes ([{changeId, changeType ('ADD'|'MODIFY'|'REMOVE'), parameterCode, parameterName, summary, beforeParam, afterParam}]).";

        String gModel = resolveGeminiModel();
        String gKey = resolveGeminiKey();
        String oModel = resolveOpenAiModel();
        String oKey = resolveOpenAiKey();
        String jsonText;
        String provider = useGemini ? "GEMINI" : "OPENAI";
        String model = useGemini ? gModel : oModel;
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

        if (useGemini) {
            String url = "https://generativelanguage.googleapis.com/v1beta/models/" + gModel + ":generateContent?key=" + gKey;
            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
                    "generationConfig", Map.of("temperature", 0.2, "response_mime_type", "application/json")
            );
            HttpResponse<String> resp = client.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) throw new IllegalStateException("Gemini refinement failed: HTTP " + resp.statusCode());
            jsonText = objectMapper.readTree(resp.body()).path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
        } else {
            String url = openaiBaseUrl.replaceAll("/+$", "") + "/chat/completions";
            Map<String, Object> body = Map.of(
                    "model", oModel,
                    "temperature", 0.2,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(Map.of("role", "user", "content", prompt))
            );
            HttpResponse<String> resp = client.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + oKey)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) throw new IllegalStateException("OpenAI refinement failed: HTTP " + resp.statusCode());
            jsonText = objectMapper.readTree(resp.body()).path("choices").path(0).path("message").path("content").asText("");
        }

        AiTemplateRefineResponse parsed = objectMapper.readValue(jsonText, AiTemplateRefineResponse.class);
        parsed.setModelProvider(provider);
        parsed.setModelName(model);
        parsed.setInstruction(instruction);
        return parsed;
    }

    private TemplateParameterDto aiParamWithRanges(String code, String name, String sectionGroup,
                                                   ParameterResultType type, String unit, int precision,
                                                   boolean mandatory, int order, String warning,
                                                   List<ReferenceRangeDto> ranges) {
        TemplateParameterDto p = aiParam(code, name, sectionGroup, type, unit, precision, mandatory, order, warning);
        p.setReferenceRanges(ranges != null ? ranges : List.of());
        return p;
    }

    private ReferenceRangeDto aiRange(Gender gender, RangeAgeGroup ageGroup, String unit,
                                      String low, String high, String critLow, String critHigh, String display) {
        return ReferenceRangeDto.builder()
                .gender(gender)
                .ageGroup(ageGroup != null ? ageGroup : RangeAgeGroup.ALL)
                .unit(unit)
                .lowValue(low != null ? new BigDecimal(low) : null)
                .highValue(high != null ? new BigDecimal(high) : null)
                .criticalLow(critLow != null ? new BigDecimal(critLow) : null)
                .criticalHigh(critHigh != null ? new BigDecimal(critHigh) : null)
                .displayText(display)
                .provenance(TemplateProvenance.AI_SUGGESTED)
                .sourceReference("AI Clinical Draft — Verify Before Publishing")
                .verifiedByProfessional(false)
                .active(true)
                .build();
    }

    private TemplateParameterDto aiParam(String code, String name, String sectionGroup,
                                         ParameterResultType type, String unit, int precision,
                                         boolean mandatory, int order, String warning) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .sectionGroup(sectionGroup)
                .resultType(type)
                .unit(unit)
                .decimalPrecision(precision)
                .mandatory(mandatory)
                .reportVisible(true)
                .displayOrder(order)
                .provenance(TemplateProvenance.AI_SUGGESTED)
                .sourceReference("AI Template Assistant")
                .extractionWarning(warning)
                .options(List.of())
                .referenceRanges(List.of())
                .build();
    }

    private TemplateParameterDto cloneDto(TemplateParameterDto src) {
        try {
            return objectMapper.treeToValue(objectMapper.valueToTree(src), TemplateParameterDto.class);
        } catch (Exception e) {
            return src;
        }
    }

    private List<ExtractedParameterPreview> buildPreviewRows(List<TemplateParameterDto> params) {
        if (params == null) return List.of();
        return params.stream().map(p -> ExtractedParameterPreview.builder()
                .parameterName(p.getParameterName())
                .unit(p.getUnit())
                .inferredResultType(p.getResultType() != null ? p.getResultType().name() : null)
                .sectionGroup(p.getSectionGroup())
                .extractedRangeText(p.getReferenceRanges() != null && !p.getReferenceRanges().isEmpty()
                        ? p.getReferenceRanges().get(0).getDisplayText() : null)
                .note(p.getExtractionWarning())
                .build()).toList();
    }

    private String toCode(String name, int idx) {
        String clean = name.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        return clean.isEmpty() ? "PARAM_" + idx : (clean.length() > 40 ? clean.substring(0, 40) : clean);
    }

    private String stripExtension(String fileName) {
        int i = fileName.lastIndexOf('.');
        return (i > 0 ? fileName.substring(0, i) : fileName).replace('_', ' ');
    }

    private String capitalizeWords(String s) {
        if (s == null || s.isBlank()) return s;
        String[] words = s.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    private String safeJson(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return null;
        }
    }

    public record AiDraftOutcome(
            String provider,
            String model,
            TemplateVersionDto draft,
            List<String> warnings,
            AiExtractedSummaryDto extractedSummary
    ) {}
}
