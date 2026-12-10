package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.ParameterResultType;
import jakarta.validation.constraints.NotBlank;
import lombok.*;

import java.math.BigDecimal;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TemplateParameterDto {
    private Long id;
    private Long parameterId;

    @NotBlank(message = "Parameter code is required")
    private String parameterCode;

    @NotBlank(message = "Parameter name is required")
    private String parameterName;

    private String description;
    private ParameterResultType resultType;
    private String unit;
    private Integer decimalPrecision;
    private BigDecimal minPermitted;
    private BigDecimal maxPermitted;
    private BigDecimal criticalLow;
    private BigDecimal criticalHigh;
    private boolean mandatory;
    private boolean reportVisible;
    private Integer displayOrder;
    private String defaultValue;
    private String interpretationInstructions;
    private String calculationFormula;
    private String structureConfigJson;
    private String sectionGroup;
    private com.curamatrix.hsm.enums.TemplateProvenance provenance;
    private String sourceReference;
    private String extractionWarning;
    private List<ParameterOptionDto> options;
    private List<ReferenceRangeDto> referenceRanges;
}
