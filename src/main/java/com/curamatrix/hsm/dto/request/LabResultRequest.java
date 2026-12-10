package com.curamatrix.hsm.dto.request;

import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.ResultFlag;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class LabResultRequest {
    private String parameterName;

    @NotBlank(message = "Result value is required")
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
}
