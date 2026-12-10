package com.curamatrix.hsm.dto.response;

import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.ResultFlag;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabResultResponse {
    private Long id;
    private String parameterName;
    private String resultValue;
    private String unit;
    private String normalRangeLow;
    private String normalRangeHigh;
    private String observations;
    private Long templateParameterId;
    private String parameterCode;
    private ParameterResultType resultType;
    private String structuredDataJson;
    private ResultFlag resultFlag;
    private String appliedRangeText;
    private Boolean isCritical;
    private String enteredByName;
    private LocalDateTime enteredAt;
}
