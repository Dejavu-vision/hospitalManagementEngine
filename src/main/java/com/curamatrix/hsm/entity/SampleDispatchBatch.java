package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.DispatchBatchStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "sample_dispatch_batches", uniqueConstraints = {
        @UniqueConstraint(name = "uk_dispatch_batch_num_tenant", columnNames = {"batch_number", "tenant_id"})
}, indexes = {
        @Index(name = "idx_dispatch_batch_tenant_status", columnList = "tenant_id, status"),
        @Index(name = "idx_dispatch_batch_partner", columnList = "tenant_id, external_lab_partner_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SampleDispatchBatch extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_number", nullable = false, length = 50)
    private String batchNumber;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "external_lab_partner_id", nullable = false)
    private ExternalLabPartner partner;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private DispatchBatchStatus status = DispatchBatchStatus.DRAFT;

    @Column(name = "courier_name", length = 120)
    private String courierName;

    @Column(name = "courier_tracking_no", length = 120)
    private String courierTrackingNo;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dispatched_by")
    private User dispatchedBy;

    @Column(name = "dispatched_at")
    private LocalDateTime dispatchedAt;

    @Column(name = "acknowledged_by_external_name", length = 120)
    private String acknowledgedByExternalName;

    @Column(name = "acknowledged_at")
    private LocalDateTime acknowledgedAt;

    @Column(name = "external_reference_no", length = 100)
    private String externalReferenceNo;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
