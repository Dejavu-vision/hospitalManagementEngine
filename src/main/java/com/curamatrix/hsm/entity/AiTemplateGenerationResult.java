package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "ai_template_generation_results", indexes = {
    @Index(name = "idx_ai_gen_res_req", columnList = "request_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiTemplateGenerationResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "request_id", nullable = false)
    private AiTemplateGenerationRequest request;

    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(name = "structured_response_json", columnDefinition = "TEXT")
    private String structuredResponseJson;

    @Column(name = "extracted_summary_json", columnDefinition = "TEXT")
    private String extractedSummaryJson;

    @Column(name = "validation_warnings_json", columnDefinition = "TEXT")
    private String validationWarningsJson;

    @Column(name = "suggested_layout", length = 60)
    private String suggestedLayout;

    @Column(name = "accepted_version_id")
    private Long acceptedVersionId;

    @Column(name = "applied_change_summary", columnDefinition = "TEXT")
    private String appliedChangeSummary;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
