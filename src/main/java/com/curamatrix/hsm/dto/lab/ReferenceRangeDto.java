package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.RangeAgeGroup;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReferenceRangeDto {
    private Long id;
    private Long tenantId;
    private Long templateParameterId;
    private Long hospitalInvestigationId;
    private String parameterCode;
    private Gender gender; // null = ANY
    private RangeAgeGroup ageGroup;
    private Integer ageMinDays;
    private Integer ageMaxDays;
    private String methodName;
    private String unit;
    private BigDecimal lowValue;
    private BigDecimal highValue;
    private BigDecimal criticalLow;
    private BigDecimal criticalHigh;
    private String qualitativeNormal;
    private String displayText;
    private boolean demoDefault;
    private com.curamatrix.hsm.enums.TemplateProvenance provenance;
    private String sourceReference;
    private boolean verifiedByProfessional;
    private String verificationNotes;
    private String reviewedByName;
    private LocalDateTime reviewedAt;
    private boolean active;
}
