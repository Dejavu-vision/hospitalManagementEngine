package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.LabReportStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "lab_report_versions", uniqueConstraints = {
        @UniqueConstraint(name = "uk_lab_report_test_version", columnNames = {"lab_test_id", "version_number"})
}, indexes = {
        @Index(name = "idx_lab_report_tenant_current", columnList = "tenant_id, is_current, status"),
        @Index(name = "idx_lab_report_test", columnList = "lab_test_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LabReportVersion extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_test_id", nullable = false)
    private LabTest labTest;

    @Column(name = "version_number", nullable = false)
    private Integer versionNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private LabReportStatus status = LabReportStatus.PENDING_VERIFICATION;

    @Column(name = "source_type", length = 30, nullable = false)
    @Builder.Default
    private String sourceType = "IN_HOUSE"; // IN_HOUSE, EXTERNAL_PDF, EXTERNAL_STRUCTURED

    @Column(name = "summary_notes", columnDefinition = "TEXT")
    private String summaryNotes;

    @Column(name = "structured_results_json", columnDefinition = "TEXT")
    private String structuredResultsJson;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "document_id")
    private LabDocument document;

    @Column(name = "external_report_ref", length = 100)
    private String externalReportRef;

    @Column(name = "is_critical", nullable = false)
    @Builder.Default
    private boolean critical = false;

    @Column(name = "critical_notes", columnDefinition = "TEXT")
    private String criticalNotes;

    @Column(name = "correction_reason", columnDefinition = "TEXT")
    private String correctionReason;

    @Column(name = "is_current", nullable = false)
    @Builder.Default
    private boolean current = true;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "verified_by")
    private User verifiedBy;

    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "critical_acknowledged_by")
    private User criticalAcknowledgedBy;

    @Column(name = "critical_acknowledged_at")
    private LocalDateTime criticalAcknowledgedAt;

    @Column(name = "critical_ack_notes", columnDefinition = "TEXT")
    private String criticalAckNotes;
}
