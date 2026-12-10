package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.RangeAgeGroup;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "lab_reference_ranges", indexes = {
    @Index(name = "idx_ref_range_tpl_param", columnList = "template_parameter_id, is_active"),
    @Index(name = "idx_ref_range_hosp_param", columnList = "tenant_id, hospital_investigation_id, parameter_code, is_active")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReferenceRange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NULL = global demonstration default; non-null = hospital-specific range override */
    @Column(name = "tenant_id")
    private Long tenantId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_parameter_id")
    private TemplateParameter templateParameter;

    @Column(name = "hospital_investigation_id")
    private Long hospitalInvestigationId;

    @Column(name = "parameter_code", nullable = false, length = 80)
    private String parameterCode;

    /** NULL = applies to ANY gender */
    @Enumerated(EnumType.STRING)
    @Column(name = "gender", length = 20)
    private Gender gender;

    @Enumerated(EnumType.STRING)
    @Column(name = "age_group", nullable = false, length = 30)
    @Builder.Default
    private RangeAgeGroup ageGroup = RangeAgeGroup.ALL;

    @Column(name = "age_min_days")
    private Integer ageMinDays;

    @Column(name = "age_max_days")
    private Integer ageMaxDays;

    @Column(name = "method_name", length = 150)
    private String methodName;

    @Column(name = "unit", length = 60)
    private String unit;

    @Column(name = "low_value", precision = 16, scale = 4)
    private BigDecimal lowValue;

    @Column(name = "high_value", precision = 16, scale = 4)
    private BigDecimal highValue;

    @Column(name = "critical_low", precision = 16, scale = 4)
    private BigDecimal criticalLow;

    @Column(name = "critical_high", precision = 16, scale = 4)
    private BigDecimal criticalHigh;

    @Column(name = "qualitative_normal", length = 150)
    private String qualitativeNormal;

    @Column(name = "display_text", length = 255)
    private String displayText;

    @Column(name = "is_demo_default", nullable = false)
    @Builder.Default
    private boolean demoDefault = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "provenance", nullable = false, length = 30)
    @Builder.Default
    private com.curamatrix.hsm.enums.TemplateProvenance provenance = com.curamatrix.hsm.enums.TemplateProvenance.MANUAL;

    @Column(name = "source_reference", length = 255)
    private String sourceReference;

    @Column(name = "verified_by_professional", nullable = false)
    @Builder.Default
    private boolean verifiedByProfessional = true;

    @Column(name = "verification_notes", length = 500)
    private String verificationNotes;

    @Column(name = "reviewed_by_name", length = 150)
    private String reviewedByName;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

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
