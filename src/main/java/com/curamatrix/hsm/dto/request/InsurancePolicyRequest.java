package com.curamatrix.hsm.dto.request;

import com.curamatrix.hsm.enums.PolicyType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class InsurancePolicyRequest {
    @NotNull(message = "Insurer / TPA is required")
    private Long payerId;
    @NotBlank(message = "Policy number is required")
    @Size(max = 100, message = "Policy number must not exceed 100 characters")
    private String policyNumber;
    @Size(max = 100, message = "Member ID must not exceed 100 characters")
    private String memberId;
    @NotNull(message = "Sum insured is required")
    @DecimalMin(value = "1.00", message = "Sum insured must be greater than zero")
    private BigDecimal sumInsured;
    @DecimalMin(value = "0.00", message = "Room rent limit cannot be negative")
    private BigDecimal roomRentLimit;
    @DecimalMin(value = "0.00", message = "Co-pay percentage cannot be negative")
    @DecimalMax(value = "100.00", message = "Co-pay percentage cannot exceed 100")
    private BigDecimal copayPct;
    private LocalDate validFrom;
    private LocalDate validTo;
    private PolicyType policyType;
}
