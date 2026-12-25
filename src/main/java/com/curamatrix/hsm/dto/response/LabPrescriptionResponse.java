package com.curamatrix.hsm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabPrescriptionResponse {
    private Long id;
    private Long patientId;
    private String patientName;
    private Long doctorId;
    private String doctorName;
    private Long appointmentId;
    private Long ipdAdmissionId;
    private String admissionNumber;
    private Long consultationId;
    private Boolean supplementary;
    private String supplementaryReason;
    private String createdByName;
    private LocalDateTime createdAt;
    private Long billingId;
    private String invoiceNumber;
    private BigDecimal totalAmount;
    private List<LabTestResponse> labTests;
}
