package com.curamatrix.hsm.dto.response;

import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.ServiceCategory;
import com.curamatrix.hsm.enums.TestStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabTestResponse {
    private Long id;
    private Long labServiceId;
    private String serviceCode;
    private Long hospitalInvestigationId;
    private Long templateVersionId;
    private String specimenBarcode;
    private String templateSnapshotJson;
    private Gender patientGender;
    private Integer patientAgeDays;
    private String labServiceName;
    private ServiceCategory category;
    private TestStatus status;
    private LocalDate testDate;
    private String notes;
    private BigDecimal billedPrice;
    private String fulfillmentType;
    private Long partnerId;
    private String partnerLabName;
    private String routingSource;
    private String billingResponsibility;
    private BigDecimal purchaseCost;
    private Integer expectedTatHours;
    private LocalDateTime expectedReportAt;
    private boolean overdue;
    private String sampleStatus;
    private LocalDateTime sampleCollectedAt;
    private LocalDateTime dispatchedAt;
    private LocalDateTime externalReceivedAt;
    private LocalDateTime rejectedAt;
    private String rejectionReason;
    private Integer recollectionCount;
    private Long dispatchBatchId;
    private Long currentReportVersionId;
    private String reportStatus;
    private Boolean hasCriticalResult;
    private Boolean criticalAcknowledged;
    private Long billingItemId;
    private String billingContext;
    private Boolean packageCovered;
    private String packageExclusionNote;
    private BigDecimal refundedAmount;
    private Long vendorInvoiceItemId;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;
    private LocalDateTime createdAt;
    private String cancellationReason;
    private List<LabResultResponse> results;
    private List<LabDocumentResponse> documents;
}
