package com.curamatrix.hsm.dto.request;

import com.curamatrix.hsm.enums.PreAuthStatus;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
public class PreAuthRequestDto {
    private Long patientId;
    private Long insurancePolicyId;
    private Long admissionId;
    private Long appointmentId;

    // Claim type: "CASHLESS" or "REIMBURSEMENT"
    private String claimType;

    // Clinical coding
    private String diagnosisCode;
    private String procedureCode;

    // Amounts
    @DecimalMin(value = "0.00", message = "Estimated amount cannot be negative")
    private BigDecimal estimatedAmount;
    @DecimalMin(value = "0.00", message = "Approved amount cannot be negative")
    private BigDecimal approvedAmount;
    @DecimalMin(value = "0.00", message = "Final claim amount cannot be negative")
    private BigDecimal finalClaimAmount;

    // Status
    private PreAuthStatus status;
    @Size(max = 100, message = "TPA reference number must not exceed 100 characters")
    private String tpaReferenceNumber;
    @Size(max = 1000, message = "Remarks must not exceed 1000 characters")
    private String remarks;
    @Size(max = 1000, message = "Query response must not exceed 1000 characters")
    private String queryResponse;

    // Enhancement
    private Boolean isEnhancement;
    private Long parentPreAuthId;

    // Category-wise approved amounts (filled when TPA approves)
    private List<PreAuthCoverageItemDto> coverageItems;
}
