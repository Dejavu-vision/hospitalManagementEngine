package com.curamatrix.hsm.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UnifiedRegistrationRequest {
    // Patient Data (Required for new, optional for existing)
    @Valid
    private PatientRequest patient;
    
    // If set, we use this patient and update if needed
    private Long existingPatientId; 
    
    // Visit Data
    @NotNull(message = "Department ID is required")
    private Long departmentId;
    private Long doctorId;
    private boolean followUp;
    private String notes;
    
    // Payment Data
    @NotBlank(message = "Payment method is required")
    private String paymentMethod;
    @DecimalMin(value = "0.00", message = "Paid amount cannot be negative")
    private BigDecimal paidAmount;
    private String paymentRemarks;
    
    // Token Assignment (optional)
    private Integer blockedTokenNumber;
}
