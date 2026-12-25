package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.TestStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "lab_tests", indexes = {
    @Index(name = "idx_labtest_tenant_date_status", columnList = "tenant_id, test_date, status"),
    @Index(name = "idx_labtest_prescription", columnList = "lab_prescription_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LabTest extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_prescription_id", nullable = false)
    private LabPrescription labPrescription;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_service_id", nullable = false)
    private LabService labService;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    @Builder.Default
    private TestStatus status = TestStatus.PENDING;

    @Column(name = "test_date", nullable = false)
    private LocalDate testDate;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "cancellation_reason", columnDefinition = "TEXT")
    private String cancellationReason;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "billed_price", nullable = false)
    private BigDecimal billedPrice;

    @Column(name = "fulfillment_type", length = 20)
    @Builder.Default
    private String fulfillmentType = "IN_HOUSE"; // IN_HOUSE, OUTSOURCED, EXTERNAL

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "external_lab_partner_id")
    private ExternalLabPartner partner;

    @Column(name = "partner_lab_name", length = 150)
    private String partnerLabName;

    @Column(name = "routing_source", length = 30)
    @Builder.Default
    private String routingSource = "AUTO_CATALOG"; // AUTO_CATALOG, MANUAL_OVERRIDE

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_responsibility", length = 30)
    @Builder.Default
    private com.curamatrix.hsm.enums.LabBillingResponsibility billingResponsibility = com.curamatrix.hsm.enums.LabBillingResponsibility.HOSPITAL_COLLECTS;

    @Column(name = "purchase_cost", precision = 12, scale = 2)
    private BigDecimal purchaseCost;

    @Column(name = "expected_tat_hours")
    private Integer expectedTatHours;

    @Column(name = "expected_report_at")
    private LocalDateTime expectedReportAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "sample_status", length = 30)
    @Builder.Default
    private com.curamatrix.hsm.enums.SampleTrackingStatus sampleStatus = com.curamatrix.hsm.enums.SampleTrackingStatus.PENDING_COLLECTION;

    @Column(name = "sample_collected_at")
    private LocalDateTime sampleCollectedAt;

    @Column(name = "sample_collected_by")
    private Long sampleCollectedBy;

    @Column(name = "dispatched_at")
    private LocalDateTime dispatchedAt;

    @Column(name = "external_received_at")
    private LocalDateTime externalReceivedAt;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    private String rejectionReason;

    @Column(name = "recollection_count")
    @Builder.Default
    private Integer recollectionCount = 0;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dispatch_batch_id")
    private SampleDispatchBatch dispatchBatch;

    @Column(name = "current_report_version_id")
    private Long currentReportVersionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "report_status", length = 30)
    private com.curamatrix.hsm.enums.LabReportStatus reportStatus;

    @Column(name = "has_critical_result")
    @Builder.Default
    private Boolean hasCriticalResult = false;

    @Column(name = "critical_acknowledged")
    @Builder.Default
    private Boolean criticalAcknowledged = false;

    @Column(name = "billing_item_id")
    private Long billingItemId;

    @Column(name = "billing_context", length = 30)
    private String billingContext; // OPD, IPD, WALK_IN, DIRECT_EXTERNAL

    @Column(name = "package_covered")
    @Builder.Default
    private Boolean packageCovered = false;

    @Column(name = "package_exclusion_note", length = 255)
    private String packageExclusionNote;

    @Column(name = "refunded_amount", precision = 12, scale = 2)
    private BigDecimal refundedAmount;

    @Column(name = "vendor_invoice_item_id")
    private Long vendorInvoiceItemId;

    @Column(name = "hospital_investigation_id")
    private Long hospitalInvestigationId;

    @Column(name = "template_version_id")
    private Long templateVersionId;

    @Column(name = "specimen_barcode", length = 100)
    private String specimenBarcode;

    @Column(name = "template_snapshot_json", columnDefinition = "TEXT")
    private String templateSnapshotJson;

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;

    @OneToMany(mappedBy = "labTest", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<LabResult> results = new ArrayList<>();

    @OneToMany(mappedBy = "labTest", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<LabDocument> documents = new ArrayList<>();
}
