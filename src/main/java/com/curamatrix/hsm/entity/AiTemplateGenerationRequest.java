package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.AiGenerationMode;
import com.curamatrix.hsm.enums.AiGenerationStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "ai_template_generation_requests", indexes = {
    @Index(name = "idx_ai_gen_req_tenant", columnList = "tenant_id, created_at"),
    @Index(name = "idx_ai_gen_req_target", columnList = "target_scope, target_investigation_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiTemplateGenerationRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NULL = Central Master request; non-null = Hospital tenant request */
    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(name = "requested_by_user_id")
    private Long requestedByUserId;

    @Column(name = "requested_by_name", length = 150)
    private String requestedByName;

    @Column(name = "target_scope", nullable = false, length = 20)
    private String targetScope; // MASTER or HOSPITAL

    @Column(name = "target_investigation_id")
    private Long targetInvestigationId;

    @Column(name = "investigation_name", nullable = false, length = 250)
    private String investigationName;

    @Column(name = "category_name", length = 150)
    private String categoryName;

    @Column(name = "instructions", columnDefinition = "TEXT")
    private String instructions;

    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 30)
    @Builder.Default
    private AiGenerationMode mode = AiGenerationMode.GENERATE;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_document_id")
    private TemplateSourceDocument sourceDocument;

    @Column(name = "model_provider", length = 80)
    private String modelProvider;

    @Column(name = "model_name", length = 120)
    private String modelName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private AiGenerationStatus status = AiGenerationStatus.PENDING;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "retry_count", nullable = false)
    @Builder.Default
    private Integer retryCount = 0;

    @Column(name = "duration_ms")
    private Long durationMs;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;
}
