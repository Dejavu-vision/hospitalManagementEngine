package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Department-wise discharge clearance checklist for an IPD admission.
 */
@Entity
@Table(name = "discharge_clearances",
        uniqueConstraints = @UniqueConstraint(name = "uk_dclr_adm_dept_tenant", columnNames = {"admission_id", "department", "tenant_id"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DischargeClearance extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admission_id", nullable = false)
    private IpdAdmission admission;

    /** PHARMACY | LABORATORY | RADIOLOGY | OT | NURSING | BILLING */
    @Column(name = "department", nullable = false, length = 40)
    private String department;

    /** PENDING | CLEARED | NOT_APPLICABLE */
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "pending_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal pendingAmount = BigDecimal.ZERO;

    @Column(name = "remarks", length = 500)
    private String remarks;

    @Column(name = "cleared_by", length = 150)
    private String clearedBy;

    @Column(name = "cleared_at")
    private LocalDateTime clearedAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
