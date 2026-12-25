package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.LabResultRequest;
import com.curamatrix.hsm.dto.request.LabTestStatusUpdateRequest;
import com.curamatrix.hsm.dto.response.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.dto.lab.ResolvedRangeResponse;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.ResultFlag;
import com.curamatrix.hsm.enums.ServiceCategory;
import com.curamatrix.hsm.enums.TestStatus;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class LabTestService {

    private final LabTestRepository labTestRepository;
    private final LabResultRepository labResultRepository;
    private final LabDocumentRepository labDocumentRepository;
    private final LabTestStatusLogRepository labTestStatusLogRepository;
    private final BillingRepository billingRepository;
    private final BillingItemRepository billingItemRepository;
    private final LabAuditService labAuditService;
    private final UserRepository userRepository;
    private final TemplateParameterRepository templateParameterRepository;
    private final ReferenceRangeRepository referenceRangeRepository;
    private final ReferenceRangeResolver referenceRangeResolver;

    private static final long MAX_FILE_SIZE = 10L * 1024 * 1024; // 10MB
    private static final Set<String> ALLOWED_FILE_TYPES = Set.of(
            "application/pdf", "image/jpeg", "image/png"
    );

    // ==================== 8.1: Test Status Management ====================

    @Transactional
    public LabTestResponse updateTestStatus(Long testId, LabTestStatusUpdateRequest request) {
        Long tenantId = TenantContext.getTenantId();
        User currentUser = getAuthenticatedUser();

        LabTest labTest = labTestRepository.findByIdAndTenantId(testId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", testId));
        if (labTest.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot add results to a cancelled lab test.");
        }

        TestStatus currentStatus = labTest.getStatus();
        TestStatus newStatus = request.getNewStatus();

        // Validate transition
        if (!currentStatus.canTransitionTo(newStatus)) {
            throw new InvalidStateTransitionException("LabTest", currentStatus.name(), newStatus.name());
        }

        // Require at least one result before completing
        if (newStatus == TestStatus.COMPLETED && !labResultRepository.existsByLabTestId(testId)) {
            throw new InvalidStateTransitionException("Cannot complete test: no results have been entered");
        }

        // Set timestamps based on transition
        if (newStatus == TestStatus.IN_PROGRESS) {
            labTest.setStartedAt(LocalDateTime.now());
        } else if (newStatus == TestStatus.COMPLETED) {
            labTest.setCompletedAt(LocalDateTime.now());
        }

        // Record cancellation reason
        if (newStatus == TestStatus.CANCELLED) {
            labTest.setCancellationReason(request.getCancellationReason());
            handleBillingCancellation(labTest);
        }

        labTest.setStatus(newStatus);
        labTest = labTestRepository.save(labTest);

        // Create status log entry
        createStatusLog(labTest, currentStatus, newStatus, currentUser, request.getCancellationReason());

        log.info("Lab test status updated: id={}, {} -> {}, tenantId={}", testId, currentStatus, newStatus, tenantId);
        return mapLabTestToResponse(labTest);
    }

    private void handleBillingCancellation(LabTest labTest) {
        Long tenantId = labTest.getTenantId();
        if (labTest.getBillingItemId() != null) {
            BillingItem exactItem = billingItemRepository.findById(labTest.getBillingItemId()).orElse(null);
            if (exactItem != null && exactItem.getBilling() != null) {
                removeOrRefundBillingItem(labTest, exactItem.getBilling(), exactItem);
                return;
            }
        }

        String labServiceName = labTest.getLabService().getServiceName();
        LabPrescription prescription = labTest.getLabPrescription();
        Patient patient = prescription.getPatient();

        // Fallback lookup for legacy tests without billingItemId
        List<Billing> billings;
        if (prescription.getAppointment() != null) {
            billings = billingRepository.findByAppointmentIdAndTenantId(
                    prescription.getAppointment().getId(), tenantId)
                    .map(List::of)
                    .orElse(List.of());
        } else {
            billings = billingRepository.findAllByPatientIdAndTenantId(patient.getId(), tenantId);
        }

        for (Billing billing : billings) {
            BillingItem itemToRemove = billing.getItems().stream()
                    .filter(item -> item.getItemType() == BillingItemType.LAB
                            && item.getDescription() != null
                            && item.getDescription().contains(labServiceName))
                    .findFirst()
                    .orElse(null);

            if (itemToRemove != null) {
                removeOrRefundBillingItem(labTest, billing, itemToRemove);
                break;
            }
        }
    }

    private void removeOrRefundBillingItem(LabTest labTest, Billing billing, BillingItem itemToRemove) {
        BigDecimal removedAmount = itemToRemove.getAmount() != null ? itemToRemove.getAmount() : BigDecimal.ZERO;
        billing.getItems().remove(itemToRemove);
        BigDecimal newTotal = billing.getTotalAmount().subtract(removedAmount).max(BigDecimal.ZERO);
        BigDecimal discount = billing.getDiscount() != null ? billing.getDiscount() : BigDecimal.ZERO;
        BigDecimal tax = billing.getTax() != null ? billing.getTax() : BigDecimal.ZERO;
        BigDecimal ins = billing.getInsuranceAdjustment() != null ? billing.getInsuranceAdjustment() : BigDecimal.ZERO;
        BigDecimal newNet = newTotal.subtract(discount).add(tax).subtract(ins).max(BigDecimal.ZERO);
        BigDecimal paid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;

        billing.setTotalAmount(newTotal);
        billing.setNetAmount(newNet);
        if (paid.compareTo(newNet) > 0) {
            BigDecimal refundDue = paid.subtract(newNet).min(removedAmount);
            labTest.setRefundedAmount(refundDue);
        }
        if (newNet.compareTo(BigDecimal.ZERO) > 0 && paid.compareTo(newNet) >= 0) {
            billing.setPaymentStatus(com.curamatrix.hsm.enums.PaymentStatus.PAID);
        } else if (paid.compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(com.curamatrix.hsm.enums.PaymentStatus.PARTIAL);
        } else {
            billing.setPaymentStatus(com.curamatrix.hsm.enums.PaymentStatus.PENDING);
        }
        billingRepository.save(billing);
        labTest.setBillingItemId(null);
        labAuditService.record(labTest.getTenantId(), "LAB_BILLING_CANCEL", labTest.getId(), "TEST_CANCEL_BILLING_SYNC",
                "Cancelled billing item ₹" + removedAmount + " for " + labTest.getLabService().getServiceName()
                        + (labTest.getRefundedAmount() != null ? (" · Refund due ₹" + labTest.getRefundedAmount()) : ""),
                null, java.util.Map.of("billingId", billing.getId(), "removedAmount", removedAmount,
                        "refundedAmount", labTest.getRefundedAmount() != null ? labTest.getRefundedAmount() : BigDecimal.ZERO));
    }

    private void createStatusLog(LabTest labTest, TestStatus previousStatus, TestStatus newStatus,
                                  User changedBy, String reason) {
        LabTestStatusLog statusLog = LabTestStatusLog.builder()
                .labTest(labTest)
                .previousStatus(previousStatus)
                .newStatus(newStatus)
                .changedBy(changedBy)
                .reason(reason)
                .build();
        statusLog.setTenantId(labTest.getTenantId());
        labTestStatusLogRepository.save(statusLog);
    }

    // ==================== 8.5: Lab Result Entry and Update ====================

    @Transactional
    public LabResultResponse addResult(Long testId, LabResultRequest request) {
        Long tenantId = TenantContext.getTenantId();
        User currentUser = getAuthenticatedUser();

        LabTest labTest = labTestRepository.findByIdAndTenantId(testId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", testId));
        if (labTest.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot add results to a cancelled lab test.");
        }

        LabResult result = LabResult.builder()
                .labTest(labTest)
                .parameterName(request.getParameterName())
                .resultValue(request.getResultValue())
                .unit(request.getUnit())
                .normalRangeLow(request.getNormalRangeLow())
                .normalRangeHigh(request.getNormalRangeHigh())
                .observations(request.getObservations())
                .templateParameterId(request.getTemplateParameterId())
                .parameterCode(request.getParameterCode())
                .resultType(request.getResultType())
                .structuredDataJson(request.getStructuredDataJson())
                .enteredBy(currentUser)
                .build();
        applyDynamicEvaluation(labTest, result, request, tenantId);
        result.setTenantId(tenantId);

        result = labResultRepository.save(result);
        log.info("Lab result added: id={}, testId={}, tenantId={}", result.getId(), testId, tenantId);
        return mapResultToResponse(result);
    }

    @Transactional
    public LabResultResponse updateResult(Long testId, Long resultId, LabResultRequest request) {
        Long tenantId = TenantContext.getTenantId();

        LabTest labTest = labTestRepository.findByIdAndTenantId(testId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", testId));

        if (labTest.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot modify results: test is cancelled");
        }
        if (labTest.getStatus() == TestStatus.COMPLETED) {
            throw new InvalidStateTransitionException("Cannot modify results: test is already completed");
        }

        LabResult result = labResultRepository.findByIdAndTenantId(resultId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabResult", "id", resultId));

        result.setParameterName(request.getParameterName());
        result.setResultValue(request.getResultValue());
        result.setUnit(request.getUnit());
        result.setNormalRangeLow(request.getNormalRangeLow());
        result.setNormalRangeHigh(request.getNormalRangeHigh());
        result.setObservations(request.getObservations());
        result.setTemplateParameterId(request.getTemplateParameterId());
        result.setParameterCode(request.getParameterCode());
        result.setResultType(request.getResultType());
        result.setStructuredDataJson(request.getStructuredDataJson());
        applyDynamicEvaluation(labTest, result, request, tenantId);

        result = labResultRepository.save(result);
        log.info("Lab result updated: id={}, testId={}, tenantId={}", resultId, testId, tenantId);
        return mapResultToResponse(result);
    }

    @Transactional(readOnly = true)
    public List<LabResultResponse> getResultsByTestId(Long testId) {
        Long tenantId = TenantContext.getTenantId();

        // Verify the test exists for this tenant
        labTestRepository.findByIdAndTenantId(testId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", testId));

        return labResultRepository.findByLabTestIdAndTenantId(testId, tenantId)
                .stream()
                .map(this::mapResultToResponse)
                .collect(Collectors.toList());
    }

    // ==================== 8.8: Document Upload and Download ====================

    @Transactional
    public LabDocumentResponse uploadDocument(Long testId, MultipartFile file) {
        Long tenantId = TenantContext.getTenantId();
        User currentUser = getAuthenticatedUser();

        LabTest labTest = labTestRepository.findByIdAndTenantId(testId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", testId));
        if (labTest.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot add results to a cancelled lab test.");
        }

        // Validate test status
        if (labTest.getStatus() == TestStatus.PENDING || labTest.getStatus() == TestStatus.CANCELLED) {
            throw new IllegalArgumentException(
                    "Cannot upload documents for a test with status " + labTest.getStatus().name());
        }

        // Validate file type
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_FILE_TYPES.contains(contentType)) {
            throw new IllegalArgumentException(
                    "Unsupported file type. Allowed types: PDF, JPEG, PNG");
        }

        // Validate file size
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException(
                    "File size exceeds the maximum allowed size of 10MB");
        }

        // Store file in tenant-isolated directory with sanitized filename
        String safeFilename = com.curamatrix.hsm.security.SecurityAccessHelper.sanitizeFilename(file.getOriginalFilename());
        Path baseDir = Paths.get("uploads", String.valueOf(tenantId), "lab-documents", String.valueOf(testId)).normalize();
        Path targetPath = baseDir.resolve(safeFilename).normalize();
        if (!targetPath.startsWith(baseDir)) {
            throw new IllegalArgumentException("Invalid file name.");
        }
        String originalFilename = safeFilename;
        String filePath = targetPath.toString().replace('\\', '/');

        try {
            Files.createDirectories(targetPath.getParent());
            Files.write(targetPath, file.getBytes());
        } catch (IOException e) {
            log.error("Failed to store document: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to store document", e);
        }

        // Create LabDocument record
        LabDocument document = LabDocument.builder()
                .labTest(labTest)
                .fileName(originalFilename)
                .filePath(filePath)
                .fileType(contentType)
                .fileSize(file.getSize())
                .uploadedBy(currentUser)
                .build();
        document.setTenantId(tenantId);

        document = labDocumentRepository.save(document);
        log.info("Document uploaded: id={}, testId={}, fileName={}, tenantId={}",
                document.getId(), testId, originalFilename, tenantId);
        return mapDocumentToResponse(document);
    }

    @Transactional(readOnly = true)
    public Resource downloadDocument(Long docId) {
        Long tenantId = TenantContext.getTenantId();

        LabDocument document = labDocumentRepository.findByIdAndTenantId(docId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabDocument", "id", docId));

        try {
            Path filePath = Paths.get(document.getFilePath());
            Resource resource = new UrlResource(filePath.toUri());
            if (!resource.exists() || !resource.isReadable()) {
                throw new ResourceNotFoundException("LabDocument", "file", document.getFilePath());
            }
            return resource;
        } catch (IOException e) {
            log.error("Failed to read document: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to read document", e);
        }
    }

    @Transactional(readOnly = true)
    public LabDocumentResponse getDocumentMetadata(Long docId) {
        Long tenantId = TenantContext.getTenantId();
        LabDocument document = labDocumentRepository.findByIdAndTenantId(docId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabDocument", "id", docId));
        return mapDocumentToResponse(document);
    }

    @Transactional(readOnly = true)
    public List<LabDocumentResponse> getDocumentsByTestId(Long testId) {
        Long tenantId = TenantContext.getTenantId();

        // Verify the test exists for this tenant
        labTestRepository.findByIdAndTenantId(testId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", testId));

        return labDocumentRepository.findByLabTestIdAndTenantId(testId, tenantId)
                .stream()
                .map(this::mapDocumentToResponse)
                .collect(Collectors.toList());
    }

    // ==================== 8.11: Dashboard Queries ====================

    @Transactional(readOnly = true)
    public List<LabTestDashboardResponse> getTodayTests(TestStatus status, ServiceCategory category) {
        LocalDate today = LocalDate.now();
        return getTestsByDateRange(today, today, status, category);
    }

    @Transactional(readOnly = true)
    public List<LabTestDashboardResponse> getTestsByDateRange(LocalDate startDate, LocalDate endDate, TestStatus status, ServiceCategory category) {
        Long tenantId = TenantContext.getTenantId();

        List<LabTest> tests;
        boolean hasDateRange = (startDate != null && endDate != null);

        if (hasDateRange) {
            if (status != null) {
                tests = labTestRepository.findByDateBetweenAndTenantIdAndStatus(startDate, endDate, tenantId, status);
            } else {
                tests = labTestRepository.findByDateBetweenAndTenantId(startDate, endDate, tenantId);
            }
        } else {
            if (status != null) {
                tests = labTestRepository.findByTenantIdAndStatus(tenantId, status);
            } else {
                tests = labTestRepository.findByTenantIdOrderByTestDateDescCreatedAtDesc(tenantId);
            }
        }

        // Apply category filter in-memory if provided
        if (category != null) {
            tests = tests.stream()
                    .filter(t -> t.getLabService().getCategory() == category)
                    .collect(Collectors.toList());
        }

        return tests.stream()
                .map(this::mapToDashboardResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public LabTestSummaryResponse getTodaySummary() {
        LocalDate today = LocalDate.now();
        return getSummaryByDateRange(today, today);
    }

    @Transactional(readOnly = true)
    public LabTestSummaryResponse getSummaryByDateRange(LocalDate startDate, LocalDate endDate) {
        Long tenantId = TenantContext.getTenantId();

        List<Object[]> statusCounts;
        if (startDate != null && endDate != null) {
            statusCounts = labTestRepository.countByStatusForDateRange(startDate, endDate, tenantId);
        } else {
            statusCounts = labTestRepository.countByStatusAll(tenantId);
        }

        long totalPending = 0;
        long totalInProgress = 0;
        long totalCompleted = 0;
        long totalCancelled = 0;

        for (Object[] row : statusCounts) {
            TestStatus rowStatus = (TestStatus) row[0];
            long count = (Long) row[1];
            switch (rowStatus) {
                case PENDING -> totalPending = count;
                case IN_PROGRESS -> totalInProgress = count;
                case COMPLETED -> totalCompleted = count;
                case CANCELLED -> totalCancelled = count;
            }
        }

        return LabTestSummaryResponse.builder()
                .totalPending(totalPending)
                .totalInProgress(totalInProgress)
                .totalCompleted(totalCompleted)
                .totalCancelled(totalCancelled)
                .build();
    }

    // ==================== Helper Methods ====================

    private void applyDynamicEvaluation(LabTest labTest, LabResult result, LabResultRequest request, Long tenantId) {
        Patient patient = labTest.getLabPrescription() != null ? labTest.getLabPrescription().getPatient() : null;
        Gender gender = patient != null ? patient.getGender() : null;
        Integer ageDays = computeAgeDays(patient != null ? patient.getDateOfBirth() : null);

        TemplateParameter tplParam = request.getTemplateParameterId() != null
                ? templateParameterRepository.findById(request.getTemplateParameterId()).orElse(null)
                : null;

        if (tplParam != null) {
            if (result.getParameterCode() == null || result.getParameterCode().isBlank()) {
                result.setParameterCode(tplParam.getParameterCode());
            }
            if (result.getResultType() == null) {
                result.setResultType(tplParam.getResultType());
            }
            if (result.getUnit() == null || result.getUnit().isBlank()) {
                result.setUnit(tplParam.getUnit());
            }

            List<ReferenceRange> candidates = new java.util.ArrayList<>();
            if (labTest.getHospitalInvestigationId() != null && result.getParameterCode() != null) {
                candidates.addAll(referenceRangeRepository
                        .findByHospitalInvestigationIdAndTenantIdAndParameterCodeAndActiveTrue(
                                labTest.getHospitalInvestigationId(), tenantId, result.getParameterCode()));
            }
            candidates.addAll(referenceRangeRepository
                    .findByTemplateParameterIdAndActiveTrueOrderByIdAsc(tplParam.getId()));

            ResolvedRangeResponse eval = referenceRangeResolver.evaluate(
                    tplParam, candidates, gender, ageDays, null, request.getResultValue());

            result.setResultFlag(request.getResultFlag() != null ? request.getResultFlag() : eval.getFlag());
            result.setAppliedRangeText(request.getAppliedRangeText() != null && !request.getAppliedRangeText().isBlank()
                    ? request.getAppliedRangeText()
                    : eval.getDisplayText());
            result.setIsCritical(request.getIsCritical() != null ? request.getIsCritical() : eval.isCritical());

            if ((result.getNormalRangeLow() == null || result.getNormalRangeLow().isBlank()) && eval.getLowValue() != null) {
                result.setNormalRangeLow(eval.getLowValue().stripTrailingZeros().toPlainString());
            }
            if ((result.getNormalRangeHigh() == null || result.getNormalRangeHigh().isBlank()) && eval.getHighValue() != null) {
                result.setNormalRangeHigh(eval.getHighValue().stripTrailingZeros().toPlainString());
            }
            return;
        }

        if (request.getResultFlag() != null) {
            result.setResultFlag(request.getResultFlag());
        } else {
            result.setResultFlag(inferFallbackFlag(request.getResultValue(), request.getNormalRangeLow(), request.getNormalRangeHigh()));
        }
        result.setAppliedRangeText(request.getAppliedRangeText());
        result.setIsCritical(Boolean.TRUE.equals(request.getIsCritical())
                || result.getResultFlag() == ResultFlag.CRITICAL_LOW
                || result.getResultFlag() == ResultFlag.CRITICAL_HIGH);
    }

    private ResultFlag inferFallbackFlag(String valStr, String lowStr, String highStr) {
        if (valStr == null || valStr.isBlank()) return ResultFlag.NORMAL;
        try {
            double val = Double.parseDouble(valStr.trim());
            if (lowStr != null && !lowStr.isBlank()) {
                double lo = Double.parseDouble(lowStr.trim());
                if (val < lo) return ResultFlag.LOW;
            }
            if (highStr != null && !highStr.isBlank()) {
                double hi = Double.parseDouble(highStr.trim());
                if (val > hi) return ResultFlag.HIGH;
            }
        } catch (NumberFormatException ignored) {
            String u = valStr.trim().toUpperCase();
            if ("POSITIVE".equals(u) || "REACTIVE".equals(u) || "DETECTED".equals(u)) {
                return ResultFlag.ABNORMAL;
            }
        }
        return ResultFlag.NORMAL;
    }

    private Integer computeAgeDays(LocalDate dob) {
        if (dob == null) return null;
        return (int) Math.max(0L, java.time.temporal.ChronoUnit.DAYS.between(dob, LocalDate.now()));
    }

    private User getAuthenticatedUser() {
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
    }

    private LabTestDashboardResponse mapToDashboardResponse(LabTest labTest) {
        Patient patient = labTest.getLabPrescription().getPatient();
        Doctor doctor = labTest.getLabPrescription().getDoctor();

        return LabTestDashboardResponse.builder()
                .id(labTest.getId())
                .labServiceId(labTest.getLabService().getId())
                .hospitalInvestigationId(labTest.getHospitalInvestigationId())
                .templateVersionId(labTest.getTemplateVersionId())
                .specimenBarcode(labTest.getSpecimenBarcode())
                .patientName(patient.getFirstName() + (patient.getLastName() != null ? " " + patient.getLastName() : ""))
                .patientCode(patient.getPatientCode())
                .patientGender(patient.getGender())
                .patientAgeDays(computeAgeDays(patient.getDateOfBirth()))
                .labServiceName(labTest.getLabService().getServiceName())
                .category(labTest.getLabService().getCategory())
                .status(labTest.getStatus())
                .doctorName(doctor != null ? doctor.getUser().getFullName() : null)
                .notes(labTest.getNotes())
                .createdAt(labTest.getCreatedAt())
                .fulfillmentType(labTest.getFulfillmentType() != null ? labTest.getFulfillmentType() : "IN_HOUSE")
                .partnerId(labTest.getPartner() != null ? labTest.getPartner().getId() : null)
                .partnerLabName(labTest.getPartnerLabName())
                .billingResponsibility(labTest.getBillingResponsibility() != null ? labTest.getBillingResponsibility().name() : "HOSPITAL_COLLECTS")
                .sampleStatus(labTest.getSampleStatus() != null ? labTest.getSampleStatus().name() : "PENDING_COLLECTION")
                .reportStatus(labTest.getReportStatus() != null ? labTest.getReportStatus().name() : null)
                .hasCriticalResult(Boolean.TRUE.equals(labTest.getHasCriticalResult()))
                .criticalAcknowledged(Boolean.TRUE.equals(labTest.getCriticalAcknowledged()))
                .expectedReportAt(labTest.getExpectedReportAt())
                .overdue(labTest.getStatus() != TestStatus.COMPLETED && labTest.getStatus() != TestStatus.CANCELLED
                        && labTest.getExpectedReportAt() != null && LocalDateTime.now().isAfter(labTest.getExpectedReportAt()))
                .billingContext(labTest.getBillingContext())
                .build();
    }

    private LabTestResponse mapLabTestToResponse(LabTest labTest) {
        Patient patient = labTest.getLabPrescription() != null ? labTest.getLabPrescription().getPatient() : null;
        return LabTestResponse.builder()
                .id(labTest.getId())
                .labServiceId(labTest.getLabService().getId())
                .hospitalInvestigationId(labTest.getHospitalInvestigationId())
                .templateVersionId(labTest.getTemplateVersionId())
                .specimenBarcode(labTest.getSpecimenBarcode())
                .templateSnapshotJson(labTest.getTemplateSnapshotJson())
                .patientGender(patient != null ? patient.getGender() : null)
                .patientAgeDays(computeAgeDays(patient != null ? patient.getDateOfBirth() : null))
                .labServiceName(labTest.getLabService().getServiceName())
                .category(labTest.getLabService().getCategory())
                .status(labTest.getStatus())
                .testDate(labTest.getTestDate())
                .notes(labTest.getNotes())
                .billedPrice(labTest.getBilledPrice())
                .fulfillmentType(labTest.getFulfillmentType() != null ? labTest.getFulfillmentType() : "IN_HOUSE")
                .partnerId(labTest.getPartner() != null ? labTest.getPartner().getId() : null)
                .partnerLabName(labTest.getPartnerLabName())
                .routingSource(labTest.getRoutingSource())
                .billingResponsibility(labTest.getBillingResponsibility() != null ? labTest.getBillingResponsibility().name() : "HOSPITAL_COLLECTS")
                .purchaseCost(labTest.getPurchaseCost())
                .expectedTatHours(labTest.getExpectedTatHours())
                .expectedReportAt(labTest.getExpectedReportAt())
                .overdue(labTest.getStatus() != TestStatus.COMPLETED && labTest.getStatus() != TestStatus.CANCELLED
                        && labTest.getExpectedReportAt() != null && LocalDateTime.now().isAfter(labTest.getExpectedReportAt()))
                .sampleStatus(labTest.getSampleStatus() != null ? labTest.getSampleStatus().name() : "PENDING_COLLECTION")
                .sampleCollectedAt(labTest.getSampleCollectedAt())
                .dispatchedAt(labTest.getDispatchedAt())
                .externalReceivedAt(labTest.getExternalReceivedAt())
                .rejectedAt(labTest.getRejectedAt())
                .rejectionReason(labTest.getRejectionReason())
                .recollectionCount(labTest.getRecollectionCount() != null ? labTest.getRecollectionCount() : 0)
                .dispatchBatchId(labTest.getDispatchBatch() != null ? labTest.getDispatchBatch().getId() : null)
                .currentReportVersionId(labTest.getCurrentReportVersionId())
                .reportStatus(labTest.getReportStatus() != null ? labTest.getReportStatus().name() : null)
                .hasCriticalResult(Boolean.TRUE.equals(labTest.getHasCriticalResult()))
                .criticalAcknowledged(Boolean.TRUE.equals(labTest.getCriticalAcknowledged()))
                .billingItemId(labTest.getBillingItemId())
                .billingContext(labTest.getBillingContext())
                .packageCovered(Boolean.TRUE.equals(labTest.getPackageCovered()))
                .packageExclusionNote(labTest.getPackageExclusionNote())
                .refundedAmount(labTest.getRefundedAmount())
                .vendorInvoiceItemId(labTest.getVendorInvoiceItemId())
                .startedAt(labTest.getStartedAt())
                .completedAt(labTest.getCompletedAt())
                .cancellationReason(labTest.getCancellationReason())
                .results(labTest.getResults() != null
                        ? labTest.getResults().stream().map(this::mapResultToResponse).collect(Collectors.toList())
                        : List.of())
                .documents(labTest.getDocuments() != null
                        ? labTest.getDocuments().stream().map(this::mapDocumentToResponse).collect(Collectors.toList())
                        : List.of())
                .build();
    }

    private LabResultResponse mapResultToResponse(LabResult result) {
        return LabResultResponse.builder()
                .id(result.getId())
                .parameterName(result.getParameterName())
                .resultValue(result.getResultValue())
                .unit(result.getUnit())
                .normalRangeLow(result.getNormalRangeLow())
                .normalRangeHigh(result.getNormalRangeHigh())
                .observations(result.getObservations())
                .templateParameterId(result.getTemplateParameterId())
                .parameterCode(result.getParameterCode())
                .resultType(result.getResultType())
                .structuredDataJson(result.getStructuredDataJson())
                .resultFlag(result.getResultFlag())
                .appliedRangeText(result.getAppliedRangeText())
                .isCritical(result.getIsCritical())
                .enteredByName(result.getEnteredBy().getFullName())
                .enteredAt(result.getEnteredAt())
                .build();
    }

    private LabDocumentResponse mapDocumentToResponse(LabDocument document) {
        return LabDocumentResponse.builder()
                .id(document.getId())
                .fileName(document.getFileName())
                .fileType(document.getFileType())
                .fileSize(document.getFileSize())
                .uploadedByName(document.getUploadedBy().getFullName())
                .uploadedAt(document.getUploadedAt())
                .downloadUrl("/api/lab-tests/documents/" + document.getId() + "/download")
                .build();
    }
}
