package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.ParameterResultType;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "investigation_parameters", indexes = {
    @Index(name = "idx_inv_param_code_tenant", columnList = "code, tenant_id"),
    @Index(name = "idx_inv_param_tenant_active", columnList = "tenant_id, is_active")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationParameter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NULL = global parameter library item; non-null = hospital-specific parameter */
    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(name = "code", nullable = false, length = 80)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_type", nullable = false, length = 40)
    @Builder.Default
    private ParameterResultType resultType = ParameterResultType.NUMERIC;

    @Column(name = "default_unit", length = 60)
    private String defaultUnit;

    @Column(name = "decimal_precision")
    @Builder.Default
    private Integer decimalPrecision = 2;

    @Column(name = "calculation_formula", length = 500)
    private String calculationFormula;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
