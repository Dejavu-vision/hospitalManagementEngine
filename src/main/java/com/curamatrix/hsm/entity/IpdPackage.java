package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Hospital-configured IPD billing package with inclusions & exclusions.
 */
@Entity
@Table(name = "ipd_packages",
        uniqueConstraints = @UniqueConstraint(name = "uk_ipd_pkg_code_tenant", columnNames = {"code", "tenant_id"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IpdPackage extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "duration_days", nullable = false)
    @Builder.Default
    private Integer durationDays = 3;

    /** Comma-separated BillingItemType values covered under this package */
    @Column(name = "included_types", length = 600)
    private String includedTypes;

    /** Comma-separated BillingItemType values explicitly excluded (billed extra) */
    @Column(name = "excluded_types", length = 600)
    private String excludedTypes;

    @Column(name = "room_type_covered", length = 50)
    private String roomTypeCovered;

    @Column(nullable = false)
    @Builder.Default
    private Boolean active = true;

    @Column(name = "created_by", length = 150)
    private String createdBy;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
