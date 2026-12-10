package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.AiGenerationMode;
import com.curamatrix.hsm.enums.AiGenerationStatus;
import lombok.*;

import java.time.LocalDateTime;
import java.util.List;

public final class AiTemplateDtos {

    private AiTemplateDtos() {}

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class TemplateSourceDocumentDto {
        private Long id;
        private Long tenantId;
        private String originalFileName;
        private String contentType;
        private Long fileSize;
        private String uploadedByName;
        private String extractedRawText;
        private String downloadUrl;
        private LocalDateTime createdAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiTemplateGenerateRequest {
        private String targetScope; // MASTER or HOSPITAL
        private Long targetInvestigationId;
        private String investigationName;
        private String categoryName;
        private String instructions;
        private Long sourceDocumentId;
        @Builder.Default
        private boolean saveAsDraft = true;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiTemplateRefineRequest {
        private String targetScope;
        private Long targetInvestigationId;
        private Long sourceDocumentId;
        private String instruction;
        private TemplateVersionDto currentDraft;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ExtractedParameterPreview {
        private String parameterName;
        private String unit;
        private String extractedRangeText;
        private String inferredResultType;
        private String sectionGroup;
        private String sourceLine;
        private boolean ambiguous;
        private String note;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiExtractedSummaryDto {
        private Long sourceDocumentId;
        private String sourceDocumentName;
        private String detectedInvestigationName;
        private String detectedCategory;
        private String detectedSampleType;
        private List<String> detectedSections;
        private List<ExtractedParameterPreview> extractedParameters;
        private List<String> missingOrAmbiguousItems;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiTemplateGenerationResponse {
        private Long requestId;
        private AiGenerationMode mode;
        private AiGenerationStatus status;
        private String modelProvider;
        private String modelName;
        private Long durationMs;
        private String errorMessage;
        private List<String> validationWarnings;
        private AiExtractedSummaryDto extractedSummary;
        private TemplateVersionDto suggestedVersion;
        private Long savedVersionId;
        private LocalDateTime createdAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiRefinementChangeItem {
        private String changeId;
        private String changeType; // ADD, MODIFY, REMOVE, REORDER
        private String parameterCode;
        private String parameterName;
        private String summary;
        private TemplateParameterDto beforeParam;
        private TemplateParameterDto afterParam;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiTemplateRefineResponse {
        private Long requestId;
        private AiGenerationStatus status;
        private String modelProvider;
        private String modelName;
        private String instruction;
        private String suggestedLayout;
        private String summary;
        private List<String> warnings;
        private List<AiRefinementChangeItem> changes;
        private String errorMessage;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiInvestigationSuggestionDto {
        private String code;
        private String name;
        private String categoryCode;
        private String categoryName;
        private String subcategory;
        private String description;
        private String investigationType; // SINGLE or PANEL
        private String sampleType;
        private String tubeName;
        private String tubeColor;
        private String specimenRequirements;
        private String collectionInstructions;
        private String processingMethodology;
        private String turnaroundTime;
        private boolean fastingRequired;
        private java.math.BigDecimal suggestedStandardPrice;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiInvestigationOnboardingRequest {
        private String targetScope; // MASTER or HOSPITAL
        private String prompt;
        private String categoryName;
        private Long sourceDocumentId;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AiInvestigationOnboardingResponse {
        private Long requestId;
        private AiGenerationStatus status;
        private String modelProvider;
        private String modelName;
        private Long durationMs;
        private String errorMessage;
        private List<String> validationWarnings;
        private AiExtractedSummaryDto extractedSummary;
        private AiInvestigationSuggestionDto suggestedInvestigation;
        private TemplateVersionDto suggestedTemplate;
        private LocalDateTime createdAt;
    }
}
