package com.curamatrix.hsm.dto.response;

import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.ServiceCategory;
import com.curamatrix.hsm.enums.TestStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabTestDashboardResponse {
    private Long id;
    private Long labServiceId;
    private Long hospitalInvestigationId;
    private Long templateVersionId;
    private String specimenBarcode;
    private String patientName;
    private String patientCode;
    private Gender patientGender;
    private Integer patientAgeDays;
    private String labServiceName;
    private ServiceCategory category;
    private TestStatus status;
    private String doctorName;
    private String notes;
    private LocalDateTime createdAt;
    private String fulfillmentType;
    private Long partnerId;
    private String partnerLabName;
    private String billingResponsibility;
    private String sampleStatus;
    private String reportStatus;
    private Boolean hasCriticalResult;
    private Boolean criticalAcknowledged;
    private LocalDateTime expectedReportAt;
    private boolean overdue;
    private String billingContext;
}
