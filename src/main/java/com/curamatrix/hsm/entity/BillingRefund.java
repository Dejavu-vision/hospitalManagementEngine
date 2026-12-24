package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.PaymentMethod;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Immutable refund / payment reversal entry linked to an IPD billing account.
 */
@Entity
@Table(name = "billing_refunds", indexes = {
    @Index(name = "idx_bref_tenant_adm", columnList = "tenant_id, admission_id"),
    @Index(name = "idx_bref_tenant_bill", columnList = "tenant_id, billing_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingRefund extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "refund_number", nullable = false, unique = true, length = 60)
    private String refundNumber;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "billing_id", nullable = false)
    private Billing billing;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admission_id")
    private IpdAdmission admission;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id")
    private Payment payment;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private PaymentMethod method;

    @Column(name = "reference_number", length = 120)
    private String referenceNumber;

    @Column(name = "reason", nullable = false, length = 500)
    private String reason;

    @Column(name = "processed_by", length = 150)
    private String processedBy;

    @Column(name = "idempotency_key", length = 160, unique = true)
    private String idempotencyKey;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
