package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.enums.InsuranceCoverage;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.*;

import java.math.BigDecimal;

@Entity
@Table(name = "billing_items", indexes = {
    @Index(name = "idx_bitem_billing_status", columnList = "billing_id, payment_status")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "billing_id", nullable = false)
    private Billing billing;

    @Column(nullable = false)
    private String description;

    @Column(nullable = false)
    private BigDecimal amount;

    @Column(nullable = false)
    @Builder.Default
    private Integer quantity = 1;

    @Enumerated(EnumType.STRING)
    @Column(name = "item_type", nullable = false, length = 50)
    private BillingItemType itemType;

    @Version
    @org.hibernate.annotations.ColumnDefault("0")
    @Builder.Default
    private Long version = 0L;

    @Enumerated(EnumType.STRING)
    @Column(name = "insurance_coverage", length = 50)
    private InsuranceCoverage insuranceCoverage;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false)
    @Builder.Default
    private PaymentStatus paymentStatus = PaymentStatus.PENDING;

    @Column(name = "paid_amount", nullable = false)
    @Builder.Default
    private BigDecimal paidAmount = BigDecimal.ZERO;

    @Column(name = "discount", nullable = false)
    @Builder.Default
    private BigDecimal discount = BigDecimal.ZERO;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_service_id")
    private HospitalService hospitalService;

    /** Optional unique idempotency key to prevent duplicate charges from retries or sweeps. */
    @Column(name = "idempotency_key", length = 160, unique = true)
    private String idempotencyKey;

    /** MANUAL, BED_ENGINE, TRANSFER, PHARMACY, LAB, RADIOLOGY, OT, CONSULTATION, NURSING, PACKAGE */
    @Column(name = "source_module", length = 40)
    private String sourceModule;

    @Column(name = "source_ref_id", length = 100)
    private String sourceRefId;

    @Column(name = "is_reversed", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    @Builder.Default
    private Boolean reversed = false;

    @Column(name = "reversal_of_item_id")
    private Long reversalOfItemId;

    @Column(name = "reversal_reason", length = 400)
    private String reversalReason;

    @Column(name = "reversed_by", length = 150)
    private String reversedBy;

    @Column(name = "reversed_at")
    private LocalDateTime reversedAt;

    @Column(name = "package_covered", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    @Builder.Default
    private Boolean packageCovered = false;

    @Column(name = "created_by_name", length = 150)
    private String createdByName;

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;
}
