package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Immutable history log of every IPD bed transfer, ICU transfer, temp OT shift, swap, or cancelled transfer.
 */
@Entity
@Table(name = "bed_transfer_logs", indexes = {
    @Index(name = "idx_btr_tenant_adm", columnList = "tenant_id, admission_id, created_at")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BedTransferLog extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admission_id", nullable = false)
    private IpdAdmission admission;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "from_bed_id", nullable = false)
    private Bed fromBed;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "to_bed_id", nullable = false)
    private Bed toBed;

    /** UPGRADE | DOWNGRADE | LATERAL | ICU | TEMP_OT | RETURN_FROM_OT | SWAP */
    @Column(name = "transfer_type", nullable = false, length = 30)
    private String transferType;

    /** CONFIRMED | CANCELLED */
    @Column(name = "status", nullable = false, length = 20)
    @Builder.Default
    private String status = "CONFIRMED";

    @Column(name = "from_daily_rate", precision = 12, scale = 2)
    private BigDecimal fromDailyRate;

    @Column(name = "to_daily_rate", precision = 12, scale = 2)
    private BigDecimal toDailyRate;

    @Column(name = "differential_posted", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal differentialPosted = BigDecimal.ZERO;

    @Column(name = "billing_item_id")
    private Long billingItemId;

    @Column(name = "previous_bed_reserved", nullable = false)
    @Builder.Default
    private Boolean previousBedReserved = false;

    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "initiated_by", length = 150)
    private String initiatedBy;

    @Column(name = "cancelled_by", length = 150)
    private String cancelledBy;

    @Column(name = "cancelled_reason", length = 500)
    private String cancelledReason;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "swap_pair_admission_id")
    private Long swapPairAdmissionId;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
