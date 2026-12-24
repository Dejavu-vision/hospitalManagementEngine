package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "diagnostic_study_files", indexes = {
    @Index(name = "idx_diag_file_order", columnList = "tenant_id, order_id"),
    @Index(name = "idx_diag_file_study_uid", columnList = "study_instance_uid")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DiagnosticStudyFile extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    private DiagnosticOrder order;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id", nullable = false)
    private Patient patient;

    @Column(name = "original_file_name", nullable = false, length = 255)
    private String originalFileName;

    @Column(name = "storage_provider", nullable = false, length = 30)
    @Builder.Default
    private String storageProvider = "LOCAL"; // LOCAL (swappable to S3)

    @Column(name = "storage_key", nullable = false, length = 500)
    private String storageKey;

    @Column(name = "mime_type", nullable = false, length = 120)
    private String mimeType;

    @Column(name = "file_kind", nullable = false, length = 30)
    private String fileKind; // IMAGE, DICOM, PDF_REPORT, SIGNED_REPORT

    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    // ── DICOM Study / Series / Instance hierarchy metadata ──────────────────
    @Column(name = "study_instance_uid", length = 128)
    private String studyInstanceUid;

    @Column(name = "series_instance_uid", length = 128)
    private String seriesInstanceUid;

    @Column(name = "sop_instance_uid", length = 128)
    private String sopInstanceUid;

    @Column(length = 40)
    private String modality;

    @Column(name = "series_description", length = 255)
    private String seriesDescription;

    @Column(name = "study_date")
    private LocalDate studyDate;

    @Column(name = "instance_number")
    private Integer instanceNumber;

    @Column(name = "uploaded_by", length = 150)
    private String uploadedBy;

    @CreationTimestamp
    @Column(name = "uploaded_at", updatable = false)
    private LocalDateTime uploadedAt;
}
