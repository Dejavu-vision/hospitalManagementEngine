package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.ResultFlag;
import lombok.*;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ResolvedRangeResponse {
    private Long rangeId;
    private String parameterCode;
    private BigDecimal lowValue;
    private BigDecimal highValue;
    private BigDecimal criticalLow;
    private BigDecimal criticalHigh;
    private String qualitativeNormal;
    private String unit;
    private String displayText;
    private String matchBasis;
    private ResultFlag flag;
    private boolean critical;
}
