package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.ParameterResultType;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "template_parameters", indexes = {
    @Index(name = "idx_tpl_param_ver_order", columnList = "template_version_id, display_order"),
    @Index(name = "idx_tpl_param_code", columnList = "parameter_code")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TemplateParameter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_version_id", nullable = false)
    private TemplateVersion templateVersion;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parameter_id")
    private InvestigationParameter parameter;

    @Column(name = "parameter_code", nullable = false, length = 80)
    private String parameterCode;

    @Column(name = "parameter_name", nullable = false, length = 200)
    private String parameterName;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_type", nullable = false, length = 40)
    @Builder.Default
    private ParameterResultType resultType = ParameterResultType.NUMERIC;

    @Column(name = "unit", length = 60)
    private String unit;

    @Column(name = "decimal_precision")
    @Builder.Default
    private Integer decimalPrecision = 2;

    @Column(name = "min_permitted", precision = 16, scale = 4)
    private BigDecimal minPermitted;

    @Column(name = "max_permitted", precision = 16, scale = 4)
    private BigDecimal maxPermitted;

    @Column(name = "critical_low", precision = 16, scale = 4)
    private BigDecimal criticalLow;

    @Column(name = "critical_high", precision = 16, scale = 4)
    private BigDecimal criticalHigh;

    @Column(name = "mandatory", nullable = false)
    @Builder.Default
    private boolean mandatory = true;

    @Column(name = "report_visible", nullable = false)
    @Builder.Default
    private boolean reportVisible = true;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;

    @Column(name = "default_value", length = 255)
    private String defaultValue;

    @Column(name = "interpretation_instructions", columnDefinition = "TEXT")
    private String interpretationInstructions;

    @Column(name = "calculation_formula", length = 500)
    private String calculationFormula;

    /** Selective JSON structure for REPEATING_GROUP / CULTURE_SENSITIVITY / STRUCTURED_OBSERVATION column schemas */
    @Column(name = "structure_config_json", columnDefinition = "TEXT")
    private String structureConfigJson;

    @Column(name = "section_group", length = 120)
    private String sectionGroup;

    @Enumerated(EnumType.STRING)
    @Column(name = "provenance", nullable = false, length = 30)
    @Builder.Default
    private com.curamatrix.hsm.enums.TemplateProvenance provenance = com.curamatrix.hsm.enums.TemplateProvenance.MANUAL;

    @Column(name = "source_reference", length = 255)
    private String sourceReference;

    @Column(name = "extraction_warning", length = 500)
    private String extractionWarning;

    @OneToMany(mappedBy = "templateParameter", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("displayOrder ASC")
    @Builder.Default
    private List<ParameterOption> options = new ArrayList<>();

    @OneToMany(mappedBy = "templateParameter", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<ReferenceRange> referenceRanges = new ArrayList<>();
}
