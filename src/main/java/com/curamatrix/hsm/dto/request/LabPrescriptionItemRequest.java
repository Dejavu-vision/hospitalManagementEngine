package com.curamatrix.hsm.dto.request;

import jakarta.validation.constraints.DecimalMin;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class LabPrescriptionItemRequest {
    private Long labServiceId;

    private String serviceCode;

    private String serviceName;

    private String category;

    @DecimalMin(value = "0.01", message = "Custom price must be greater than 0")
    private BigDecimal customPrice;

    private String notes;

    private String fulfillmentType; // IN_HOUSE, OUTSOURCED, EXTERNAL

    private Long partnerId;

    private String partnerLabName;

    private String billingResponsibility; // HOSPITAL_COLLECTS, DIRECT_PATIENT_PAY

    private Boolean packageCovered;

    private String packageExclusionNote;
}
