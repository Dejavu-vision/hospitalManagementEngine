package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Immutable audit log for every IPD billing, transfer, discount, package, payment, refund, and discharge event.
 */
@Entity
@Table(name = "ipd_billing_audit_logs", indexes = {
    @Index(name = "idx_ipdaud_tenant_adm_ts", columnList = "tenant_id, admission_id, created_at"),
    @Index(name = "idx_ipdaud_tenant_ts", columnList = "tenant_id, created_at")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IpdBillingAuditLog extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "admission_id")
    private Long admissionId;

    @Column(name = "billing_id")
    private Long billingId;

    @Column(name = "action", nullable = false, length = 60)
    private String action;

    @Column(name = "entity_type", length = 40)
    private String entityType;

    @Column(name = "entity_id")
    private Long entityId;

    @Column(name = "amount", precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "details", columnDefinition = "TEXT")
    private String details;

    @Column(name = "actor", length = 150)
    private String actor;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
