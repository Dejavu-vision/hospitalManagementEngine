package com.curamatrix.hsm.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class LabPrescriptionRequest {
    @NotNull(message = "Patient ID is required")
    private Long patientId;

    private Long appointmentId; // Required for OPD; optional if ipdAdmissionId is provided

    private Long ipdAdmissionId; // Required for IPD admission-scoped orders

    private Long consultationId; // Optional Diagnosis / consultation ID

    private Boolean supplementary;

    private String supplementaryReason;

    @NotEmpty(message = "At least one lab service item is required")
    @Valid
    private List<LabPrescriptionItemRequest> items;
}
