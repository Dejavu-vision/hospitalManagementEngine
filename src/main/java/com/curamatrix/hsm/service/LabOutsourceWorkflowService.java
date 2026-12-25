package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.*;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class LabOutsourceWorkflowService {

    private final LabTestRepository labTestRepository;
    private final LabServiceRepository labServiceRepository;
    private final LabTestService labTestService;
    private final LabTestStatusLogRepository labTestStatusLogRepository;
    private final LabResultRepository labResultRepository;
    private final ExternalLabPartnerRepository partnerRepository;
    private final ExternalLabTestMappingRepository mappingRepository;
    private final SampleDispatchBatchRepository batchRepository;
    private final LabSampleEventRepository sampleEventRepository;
    private final LabReportVersionRepository reportVersionRepository;
    private final ExternalLabVendorInvoiceRepository vendorInvoiceRepository;
    private final ExternalLabVendorInvoiceItemRepository vendorInvoiceItemRepository;
    private final ExternalLabVendorPaymentRepository vendorPaymentRepository;
    private final LabNotificationRepository notificationRepository;
    private final BillingRepository billingRepository;
    private final BillingItemRepository billingItemRepository;
    private final IpdAdmissionRepository ipdAdmissionRepository;
    private final UserRepository userRepository;
    private final LabAuditService labAuditService;

    // ─── Summary & Filtered Views ─────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> getWorkflowSummary() {
        Long tenantId = requireTenantId();
        List<LabTest> all = labTestRepository.findByTenantIdOrderByTestDateDescCreatedAtDesc(tenantId);
        LocalDateTime now = LocalDateTime.now();

        long inHouse = 0, outsourced = 0, pendingExternal = 0, completedReports = 0, overdue = 0, criticalOpen = 0, awaitingDispatch = 0;
        for (LabTest t : all) {
            if (t.getStatus() == TestStatus.CANCELLED) continue;
            boolean isOut = "OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType());
            if (isOut) {
                outsourced++;
                if (t.getStatus() != TestStatus.COMPLETED) {
                    pendingExternal++;
                    if (t.getSampleStatus() == SampleTrackingStatus.COLLECTED && t.getDispatchBatch() == null) {
                        awaitingDispatch++;
                    }
                }
            } else {
                inHouse++;
            }
            if (t.getStatus() == TestStatus.COMPLETED || t.getReportStatus() == LabReportStatus.VERIFIED
                    || t.getReportStatus() == LabReportStatus.CORRECTED || t.getReportStatus() == LabReportStatus.FINAL) {
                completedReports++;
            }
            if (isOverdue(t, now)) overdue++;
            if (Boolean.TRUE.equals(t.getHasCriticalResult()) && !Boolean.TRUE.equals(t.getCriticalAcknowledged())) {
                criticalOpen++;
            }
        }

        List<ExternalLabVendorInvoice> invs = vendorInvoiceRepository.findByTenantIdOrderByCreatedAtDesc(tenantId);
        BigDecimal vendorOutstanding = invs.stream()
                .filter(i -> i.getStatus() != VendorInvoiceStatus.CANCELLED)
                .map(i -> i.getOutstandingAmount() != null ? i.getOutstandingAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        long unbilledVendorCount = all.stream()
                .filter(this::isVendorBillable)
                .filter(t -> t.getVendorInvoiceItemId() == null)
                .count();

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("inHouseCount", inHouse);
        m.put("outsourcedCount", outsourced);
        m.put("awaitingDispatchCount", awaitingDispatch);
        m.put("pendingExternalReportsCount", pendingExternal);
        m.put("completedReportsCount", completedReports);
        m.put("overdueCount", overdue);
        m.put("criticalUnackedCount", criticalOpen);
        m.put("unbilledVendorCount", unbilledVendorCount);
        m.put("vendorOutstanding", vendorOutstanding);
        m.put("openCriticalNotifications", notificationRepository.countByTenantIdAndCriticalTrueAndAcknowledgedAtIsNull(tenantId));
        return m;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listTests(String view, Long partnerId, String sampleStatus,
                                                String search, LocalDate startDate, LocalDate endDate) {
        return listTests(view, partnerId, sampleStatus, search, startDate, endDate, null, null, null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listTests(String view, Long partnerId, String sampleStatus,
                                                String search, LocalDate startDate, LocalDate endDate,
                                                Long patientId, Long appointmentId, Long admissionId) {
        Long tenantId = requireTenantId();
        List<LabTest> tests = (startDate != null && endDate != null)
                ? labTestRepository.findByDateBetweenAndTenantId(startDate, endDate, tenantId)
                : labTestRepository.findByTenantIdOrderByTestDateDescCreatedAtDesc(tenantId);

        LocalDateTime now = LocalDateTime.now();
        String v = view != null ? view.trim().toUpperCase() : "ALL";
        String q = search != null ? search.trim().toLowerCase() : null;

        return tests.stream().filter(t -> {
            boolean isOut = "OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType());
            boolean isCompleted = t.getStatus() == TestStatus.COMPLETED
                    || t.getReportStatus() == LabReportStatus.VERIFIED
                    || t.getReportStatus() == LabReportStatus.CORRECTED
                    || t.getReportStatus() == LabReportStatus.FINAL;
            boolean viewMatch = switch (v) {
                case "IN_HOUSE" -> !isOut && !"EXTERNAL".equalsIgnoreCase(t.getFulfillmentType());
                case "OUTSOURCED" -> isOut || "EXTERNAL".equalsIgnoreCase(t.getFulfillmentType());
                case "AWAITING_DISPATCH" -> isOut && t.getStatus() != TestStatus.CANCELLED
                        && t.getStatus() != TestStatus.COMPLETED
                        && t.getSampleStatus() == SampleTrackingStatus.COLLECTED
                        && t.getDispatchBatch() == null;
                case "PENDING_EXTERNAL_REPORTS" -> isOut && t.getStatus() != TestStatus.CANCELLED && !isCompleted;
                case "COMPLETED_REPORTS" -> isCompleted;
                case "OVERDUE" -> isOverdue(t, now);
                case "CRITICAL" -> Boolean.TRUE.equals(t.getHasCriticalResult());
                default -> true;
            };
            if (!viewMatch) return false;
            if (partnerId != null && (t.getPartner() == null || !partnerId.equals(t.getPartner().getId()))) return false;
            LabPrescription rxScope = t.getLabPrescription();
            if (patientId != null && (rxScope == null || rxScope.getPatient() == null || !patientId.equals(rxScope.getPatient().getId()))) return false;
            if (appointmentId != null && (rxScope == null || rxScope.getAppointment() == null || !appointmentId.equals(rxScope.getAppointment().getId()))) return false;
            if (admissionId != null && (rxScope == null || rxScope.getIpdAdmission() == null || !admissionId.equals(rxScope.getIpdAdmission().getId()))) return false;
            if (sampleStatus != null && !sampleStatus.isBlank() && !"ALL".equalsIgnoreCase(sampleStatus)) {
                String cur = t.getSampleStatus() != null ? t.getSampleStatus().name() : "PENDING_COLLECTION";
                if (!cur.equalsIgnoreCase(sampleStatus)) return false;
            }
            if (q != null && !q.isEmpty()) {
                Patient p = t.getLabPrescription() != null ? t.getLabPrescription().getPatient() : null;
                String patName = p != null ? ((p.getFirstName() != null ? p.getFirstName() : "") + " " + (p.getLastName() != null ? p.getLastName() : "")).toLowerCase() : "";
                String patCode = p != null && p.getPatientCode() != null ? p.getPatientCode().toLowerCase() : "";
                String svcName = t.getLabService() != null && t.getLabService().getServiceName() != null ? t.getLabService().getServiceName().toLowerCase() : "";
                String barcode = t.getSpecimenBarcode() != null ? t.getSpecimenBarcode().toLowerCase() : "";
                String partnerName = t.getPartnerLabName() != null ? t.getPartnerLabName().toLowerCase() : "";
                if (!patName.contains(q) && !patCode.contains(q) && !svcName.contains(q)
                        && !barcode.contains(q) && !partnerName.contains(q)) {
                    return false;
                }
            }
            return true;
        }).map(t -> mapWorkflowTest(t, now)).toList();
    }

    // ─── Routing Change (with billing sync + audit trail) ─────────────────────

    @Transactional
    public Map<String, Object> changeRouting(Long labTestId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        LabTest test = labTestRepository.findByIdAndTenantId(labTestId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", labTestId));

        if (test.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot process sample for a cancelled lab test.");
        }

        if (test.getStatus() == TestStatus.CANCELLED || test.getStatus() == TestStatus.COMPLETED) {
            throw new InvalidStateTransitionException("Cannot change routing for a " + test.getStatus() + " test.");
        }
        if (test.getVendorInvoiceItemId() != null) {
            throw new IllegalArgumentException("Cannot change routing after test has been added to a vendor invoice.");
        }

        String rawFt = clean(asStr(req.get("fulfillmentType")));
        if (rawFt == null || !Set.of("IN_HOUSE", "OUTSOURCED", "EXTERNAL").contains(rawFt.toUpperCase())) {
            throw new IllegalArgumentException("fulfillmentType must be IN_HOUSE, OUTSOURCED, or EXTERNAL.");
        }
        String nextFt = rawFt.toUpperCase();
        String reason = clean(asStr(req.get("reason")));
        if (reason == null) {
            throw new IllegalArgumentException("Reason is required when changing test routing.");
        }

        Map<String, Object> before = mapWorkflowTest(test, LocalDateTime.now());
        BillingItem linkedItem = test.getBillingItemId() != null
                ? billingItemRepository.findById(test.getBillingItemId()).orElse(null) : null;
        if (linkedItem != null && linkedItem.getPaidAmount() != null && linkedItem.getPaidAmount().compareTo(BigDecimal.ZERO) > 0
                && "EXTERNAL".equals(nextFt)) {
            throw new IllegalArgumentException("Cannot switch to patient-direct-pay after hospital has already collected payment.");
        }

        LabBillingResponsibility resp = LabBillingResponsibility.HOSPITAL_COLLECTS;
        String respStr = clean(asStr(req.get("billingResponsibility")));
        if (respStr != null) {
            resp = LabBillingResponsibility.valueOf(respStr.toUpperCase());
        } else if ("EXTERNAL".equals(nextFt)) {
            resp = LabBillingResponsibility.DIRECT_PATIENT_PAY;
        }

        ExternalLabPartner partner = null;
        ExternalLabTestMapping mapping = null;
        if ("OUTSOURCED".equals(nextFt)) {
            Long partnerId = asLong(req.get("partnerId"));
            if (partnerId != null) {
                partner = partnerRepository.findByIdAndTenantId(partnerId, tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", partnerId));
            } else {
                List<ExternalLabTestMapping> maps = mappingRepository
                        .findByTenantIdAndLabServiceIdAndActiveTrueOrderByPrimaryDescIdAsc(tenantId, test.getLabService().getId());
                if (!maps.isEmpty()) {
                    mapping = maps.get(0);
                    partner = mapping.getPartner();
                } else if (test.getLabService().getDefaultPartnerId() != null) {
                    partner = partnerRepository.findByIdAndTenantId(test.getLabService().getDefaultPartnerId(), tenantId).orElse(null);
                }
            }
            if (partner != null && mapping == null) {
                mapping = mappingRepository
                        .findByTenantIdAndPartnerIdAndLabServiceId(tenantId, partner.getId(), test.getLabService().getId())
                        .orElse(null);
            }
            if (partner == null) {
                throw new IllegalArgumentException("Please select an external laboratory partner for outsourced routing.");
            }
            if (respStr == null) {
                resp = mapping != null && mapping.getBillingResponsibility() != null
                        ? mapping.getBillingResponsibility()
                        : partner.getDefaultBillingResponsibility();
            }
        }

        BigDecimal nextPurchase = BigDecimal.ZERO;
        BigDecimal nextPatientPrice;
        Integer tatHours = test.getLabService().getDefaultTurnaroundHours();

        if ("EXTERNAL".equals(nextFt) || resp == LabBillingResponsibility.DIRECT_PATIENT_PAY) {
            nextPatientPrice = BigDecimal.ZERO;
            if ("OUTSOURCED".equals(nextFt)) {
                nextPurchase = mapping != null && mapping.getPurchasePrice() != null ? mapping.getPurchasePrice() : BigDecimal.ZERO;
                tatHours = mapping != null && mapping.getTatHours() != null ? mapping.getTatHours() : partner.getDefaultTatHours();
            }
        } else if ("OUTSOURCED".equals(nextFt)) {
            nextPurchase = mapping != null && mapping.getPurchasePrice() != null
                    ? mapping.getPurchasePrice()
                    : (test.getLabService().getDefaultPurchasePrice() != null ? test.getLabService().getDefaultPurchasePrice() : BigDecimal.ZERO);
            BigDecimal overridePrice = asBigDecimal(req.get("patientPrice"));
            nextPatientPrice = overridePrice != null
                    ? overridePrice
                    : (mapping != null && mapping.getPatientPrice() != null ? mapping.getPatientPrice() : test.getLabService().getDefaultPrice());
            tatHours = mapping != null && mapping.getTatHours() != null ? mapping.getTatHours() : partner.getDefaultTatHours();
        } else {
            BigDecimal overridePrice = asBigDecimal(req.get("patientPrice"));
            nextPatientPrice = overridePrice != null ? overridePrice : test.getLabService().getDefaultPrice();
            test.setDispatchBatch(null);
        }

        if (Boolean.TRUE.equals(test.getPackageCovered())) {
            nextPatientPrice = BigDecimal.ZERO;
        }

        test.setFulfillmentType(nextFt);
        test.setPartner(partner);
        test.setPartnerLabName(partner != null ? partner.getName() : null);
        test.setBillingResponsibility(resp);
        test.setPurchaseCost(nextPurchase);
        test.setBilledPrice(nextPatientPrice);
        test.setRoutingSource("MANUAL_OVERRIDE");
        test.setExpectedTatHours(tatHours);
        if (tatHours != null && tatHours > 0) {
            LocalDateTime anchor = test.getSampleCollectedAt() != null ? test.getSampleCollectedAt()
                    : (test.getCreatedAt() != null ? test.getCreatedAt() : LocalDateTime.now());
            test.setExpectedReportAt(anchor.plusHours(tatHours));
        }

        // Sync linked BillingItem safely (no duplicate billing!)
        syncBillingOnRoutingChange(test, linkedItem, tenantId);

        test = labTestRepository.save(test);
        Map<String, Object> after = mapWorkflowTest(test, LocalDateTime.now());

        labAuditService.record(tenantId, "LAB_TEST_ROUTING", test.getId(), "ROUTING_CHANGE",
                "Routing changed to " + nextFt + (partner != null ? (" (" + partner.getName() + ")") : "") + " · " + reason,
                before, after);

        notifyDoctor(tenantId, test, LabNotificationType.ROUTING_CHANGED,
                "Lab test routing changed: " + test.getLabService().getServiceName(),
                "Routed to " + nextFt + (partner != null ? " (" + partner.getName() + ")" : "") + ". Reason: " + reason,
                false, actor);

        return after;
    }

    // ─── Sample Chain-of-Custody ──────────────────────────────────────────────

    @Transactional
    public Map<String, Object> recordSampleEvent(Long labTestId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        LabTest test = labTestRepository.findByIdAndTenantId(labTestId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", labTestId));

        if (test.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot process sample for a cancelled lab test.");
        }

        String statusStr = reqStr(req, "status", "status is required.");
        SampleTrackingStatus target = SampleTrackingStatus.valueOf(statusStr.trim().toUpperCase());
        SampleTrackingStatus current = test.getSampleStatus() != null ? test.getSampleStatus() : SampleTrackingStatus.PENDING_COLLECTION;

        if (!current.canTransitionTo(target)) {
            throw new InvalidStateTransitionException("Sample", current.name(), target.name());
        }

        String rejectionReason = clean(asStr(req.get("rejectionReason")));
        if ((target == SampleTrackingStatus.REJECTED || target == SampleTrackingStatus.RECOLLECTION_REQUIRED) && rejectionReason == null) {
            throw new IllegalArgumentException("Rejection / recollection reason is required.");
        }

        String barcode = clean(asStr(req.get("barcode")));
        if (barcode != null) {
            test.setSpecimenBarcode(barcode);
        } else if (test.getSpecimenBarcode() == null || test.getSpecimenBarcode().isBlank()) {
            test.setSpecimenBarcode(generateBarcode(test.getLabService()));
        }

        LocalDateTime now = LocalDateTime.now();
        switch (target) {
            case COLLECTED -> {
                if (current == SampleTrackingStatus.REJECTED || current == SampleTrackingStatus.RECOLLECTION_REQUIRED) {
                    test.setRecollectionCount((test.getRecollectionCount() != null ? test.getRecollectionCount() : 0) + 1);
                    test.setRejectionReason(null);
                    test.setRejectedAt(null);
                    test.setDispatchBatch(null);
                }
                test.setSampleCollectedAt(now);
                test.setSampleCollectedBy(actor.getId());
                if (test.getExpectedTatHours() != null && test.getExpectedTatHours() > 0) {
                    test.setExpectedReportAt(now.plusHours(test.getExpectedTatHours()));
                }
            }
            case DISPATCHED -> test.setDispatchedAt(now);
            case RECEIVED_EXTERNAL -> test.setExternalReceivedAt(now);
            case PROCESSING -> {
                if (test.getStatus() == TestStatus.PENDING) {
                    test.setStatus(TestStatus.IN_PROGRESS);
                    test.setStartedAt(now);
                    logTestStatus(test, TestStatus.PENDING, TestStatus.IN_PROGRESS, actor, "Sample processing started");
                }
            }
            case REJECTED, RECOLLECTION_REQUIRED -> {
                test.setRejectedAt(now);
                test.setRejectionReason(rejectionReason);
                notifyDoctor(tenantId, test, LabNotificationType.SAMPLE_REJECTED,
                        "Sample rejected: " + test.getLabService().getServiceName(),
                        "Reason: " + rejectionReason + ". Recollection required.",
                        false, actor);
            }
            case COMPLETED -> {
                if (test.getStatus() != TestStatus.COMPLETED) {
                    TestStatus prev = test.getStatus();
                    test.setStatus(TestStatus.COMPLETED);
                    test.setCompletedAt(now);
                    logTestStatus(test, prev, TestStatus.COMPLETED, actor, "Sample workflow completed");
                }
            }
            default -> {}
        }

        test.setSampleStatus(target);
        test = labTestRepository.save(test);

        LabSampleEvent ev = LabSampleEvent.builder()
                .labTest(test)
                .dispatchBatch(test.getDispatchBatch())
                .status(target)
                .barcode(test.getSpecimenBarcode())
                .location(clean(asStr(req.get("location"))))
                .rejectionReason(rejectionReason)
                .notes(clean(asStr(req.get("notes"))))
                .performedBy(actor)
                .build();
        ev.setTenantId(tenantId);
        sampleEventRepository.save(ev);

        labAuditService.record(tenantId, "LAB_SAMPLE", test.getId(), "SAMPLE_" + target.name(),
                "Sample " + test.getSpecimenBarcode() + " → " + target.name()
                        + (rejectionReason != null ? (" (" + rejectionReason + ")") : ""),
                Map.of("sampleStatus", current.name()),
                Map.of("sampleStatus", target.name(), "barcode", test.getSpecimenBarcode()));

        return mapWorkflowTest(test, now);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listSampleEvents(Long labTestId) {
        Long tenantId = requireTenantId();
        return sampleEventRepository.findByLabTestIdAndTenantIdOrderByPerformedAtAsc(labTestId, tenantId)
                .stream().map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", e.getId());
                    m.put("labTestId", e.getLabTest().getId());
                    m.put("batchId", e.getDispatchBatch() != null ? e.getDispatchBatch().getId() : null);
                    m.put("batchNumber", e.getDispatchBatch() != null ? e.getDispatchBatch().getBatchNumber() : null);
                    m.put("status", e.getStatus().name());
                    m.put("barcode", e.getBarcode());
                    m.put("location", e.getLocation());
                    m.put("rejectionReason", e.getRejectionReason());
                    m.put("notes", e.getNotes());
                    m.put("performedByName", e.getPerformedBy() != null ? e.getPerformedBy().getFullName() : null);
                    m.put("performedAt", e.getPerformedAt());
                    return m;
                }).toList();
    }

    // ─── Dispatch Batches ─────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listBatches(String status, Long partnerId) {
        Long tenantId = requireTenantId();
        List<SampleDispatchBatch> list;
        if (partnerId != null) {
            list = batchRepository.findByTenantIdAndPartnerIdOrderByCreatedAtDesc(tenantId, partnerId);
        } else if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            list = batchRepository.findByTenantIdAndStatusOrderByCreatedAtDesc(tenantId, DispatchBatchStatus.valueOf(status.toUpperCase()));
        } else {
            list = batchRepository.findByTenantIdOrderByCreatedAtDesc(tenantId);
        }
        return list.stream().map(this::mapBatch).toList();
    }

    @Transactional
    public Map<String, Object> createBatch(Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        Long partnerId = asLong(req.get("partnerId"));
        if (partnerId == null) throw new IllegalArgumentException("partnerId is required.");
        ExternalLabPartner partner = partnerRepository.findByIdAndTenantId(partnerId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", partnerId));

        List<Long> testIds = asLongList(req.get("labTestIds"));
        if (testIds.isEmpty()) throw new IllegalArgumentException("Select at least one collected outsourced test.");

        List<LabTest> tests = labTestRepository.findByTenantIdAndIdIn(tenantId, testIds);
        if (tests.size() != testIds.size()) {
            throw new ResourceNotFoundException("LabTest", "ids", testIds.toString());
        }
        for (LabTest t : tests) {
            if (!"OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType())) {
                throw new IllegalArgumentException("Test '" + t.getLabService().getServiceName() + "' is not marked as OUTSOURCED.");
            }
            if (t.getStatus() == TestStatus.CANCELLED) {
                throw new InvalidStateTransitionException("Cannot dispatch a cancelled lab test: " + t.getLabService().getServiceName());
            }
            if (t.getPartner() == null || !t.getPartner().getId().equals(partnerId)) {
                throw new IllegalArgumentException("Test '" + t.getLabService().getServiceName() + "' is routed to a different external lab partner.");
            }
            if (t.getDispatchBatch() != null && t.getSampleStatus() == SampleTrackingStatus.DISPATCHED) {
                throw new IllegalArgumentException("Test '" + t.getLabService().getServiceName() + "' is already in an active dispatch batch.");
            }
            if (t.getSampleStatus() != SampleTrackingStatus.COLLECTED) {
                throw new IllegalArgumentException("Sample must be COLLECTED before dispatch: " + t.getLabService().getServiceName());
            }
        }

        String datePart = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        long seq = batchRepository.countByTenantId(tenantId) + 1;
        String batchNumber = "DSP-" + datePart + "-" + String.format("%04d", seq)
                + "-" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();

        boolean dispatchNow = Boolean.parseBoolean(String.valueOf(req.get("dispatchNow")));
        LocalDateTime now = LocalDateTime.now();

        SampleDispatchBatch batch = SampleDispatchBatch.builder()
                .batchNumber(batchNumber)
                .partner(partner)
                .status(dispatchNow ? DispatchBatchStatus.DISPATCHED : DispatchBatchStatus.DRAFT)
                .courierName(clean(asStr(req.get("courierName"))))
                .courierTrackingNo(clean(asStr(req.get("courierTrackingNo"))))
                .dispatchedBy(dispatchNow ? actor : null)
                .dispatchedAt(dispatchNow ? now : null)
                .notes(clean(asStr(req.get("notes"))))
                .createdBy(actor)
                .build();
        batch.setTenantId(tenantId);
        batch = batchRepository.save(batch);

        for (LabTest t : tests) {
            t.setDispatchBatch(batch);
            if (dispatchNow) {
                t.setSampleStatus(SampleTrackingStatus.DISPATCHED);
                t.setDispatchedAt(now);
                LabSampleEvent ev = LabSampleEvent.builder()
                        .labTest(t)
                        .dispatchBatch(batch)
                        .status(SampleTrackingStatus.DISPATCHED)
                        .barcode(t.getSpecimenBarcode())
                        .location("Dispatched to " + partner.getName())
                        .notes("Batch " + batchNumber + (batch.getCourierTrackingNo() != null ? " · Tracking " + batch.getCourierTrackingNo() : ""))
                        .performedBy(actor)
                        .build();
                ev.setTenantId(tenantId);
                sampleEventRepository.save(ev);
            }
            labTestRepository.save(t);
        }

        labAuditService.record(tenantId, "DISPATCH_BATCH", batch.getId(),
                dispatchNow ? "BATCH_DISPATCH" : "BATCH_CREATE",
                "Batch " + batchNumber + " (" + tests.size() + " samples) → " + partner.getName(),
                null, mapBatch(batch));
        return mapBatch(batch);
    }

    @Transactional
    public Map<String, Object> dispatchBatch(Long batchId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        SampleDispatchBatch batch = batchRepository.findByIdAndTenantId(batchId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SampleDispatchBatch", "id", batchId));
        if (batch.getStatus() != DispatchBatchStatus.DRAFT) {
            throw new InvalidStateTransitionException("DispatchBatch", batch.getStatus().name(), "DISPATCHED");
        }
        LocalDateTime now = LocalDateTime.now();
        batch.setCourierName(clean(asStr(req.get("courierName"))) != null ? clean(asStr(req.get("courierName"))) : batch.getCourierName());
        batch.setCourierTrackingNo(clean(asStr(req.get("courierTrackingNo"))) != null ? clean(asStr(req.get("courierTrackingNo"))) : batch.getCourierTrackingNo());
        batch.setNotes(clean(asStr(req.get("notes"))) != null ? clean(asStr(req.get("notes"))) : batch.getNotes());
        batch.setStatus(DispatchBatchStatus.DISPATCHED);
        batch.setDispatchedBy(actor);
        batch.setDispatchedAt(now);
        batch = batchRepository.save(batch);

        List<LabTest> tests = labTestRepository.findByDispatchBatchIdAndTenantIdOrderByIdAsc(batch.getId(), tenantId);
        for (LabTest t : tests) {
            if (t.getSampleStatus() == SampleTrackingStatus.COLLECTED) {
                t.setSampleStatus(SampleTrackingStatus.DISPATCHED);
                t.setDispatchedAt(now);
                labTestRepository.save(t);
                LabSampleEvent ev = LabSampleEvent.builder()
                        .labTest(t).dispatchBatch(batch).status(SampleTrackingStatus.DISPATCHED)
                        .barcode(t.getSpecimenBarcode()).location("Dispatched to " + batch.getPartner().getName())
                        .notes("Batch " + batch.getBatchNumber()).performedBy(actor).build();
                ev.setTenantId(tenantId);
                sampleEventRepository.save(ev);
            }
        }
        labAuditService.record(tenantId, "DISPATCH_BATCH", batch.getId(), "BATCH_DISPATCH",
                "Dispatched batch " + batch.getBatchNumber() + " to " + batch.getPartner().getName(), null, mapBatch(batch));
        return mapBatch(batch);
    }

    @Transactional
    public Map<String, Object> acknowledgeBatch(Long batchId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        SampleDispatchBatch batch = batchRepository.findByIdAndTenantId(batchId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SampleDispatchBatch", "id", batchId));
        if (batch.getStatus() != DispatchBatchStatus.DISPATCHED && batch.getStatus() != DispatchBatchStatus.PARTIALLY_RECEIVED) {
            throw new InvalidStateTransitionException("DispatchBatch", batch.getStatus().name(), "RECEIVED");
        }
        String ackName = reqStr(req, "acknowledgedByExternalName", "External lab contact name is required.");
        String extRef = clean(asStr(req.get("externalReferenceNo")));
        List<Long> rejectedIds = asLongList(req.get("rejectedTestIds"));
        String rejReason = clean(asStr(req.get("rejectionReason")));
        LocalDateTime now = LocalDateTime.now();

        batch.setAcknowledgedByExternalName(ackName);
        batch.setExternalReferenceNo(extRef);
        batch.setAcknowledgedAt(now);
        batch.setStatus(rejectedIds.isEmpty() ? DispatchBatchStatus.RECEIVED : DispatchBatchStatus.PARTIALLY_RECEIVED);
        batch = batchRepository.save(batch);

        List<LabTest> tests = labTestRepository.findByDispatchBatchIdAndTenantIdOrderByIdAsc(batch.getId(), tenantId);
        for (LabTest t : tests) {
            if (rejectedIds.contains(t.getId())) {
                t.setSampleStatus(SampleTrackingStatus.REJECTED);
                t.setRejectedAt(now);
                t.setRejectionReason(rejReason != null ? rejReason : "Rejected at external lab receipt");
                labTestRepository.save(t);
                LabSampleEvent ev = LabSampleEvent.builder()
                        .labTest(t).dispatchBatch(batch).status(SampleTrackingStatus.REJECTED)
                        .barcode(t.getSpecimenBarcode()).location(batch.getPartner().getName())
                        .rejectionReason(t.getRejectionReason()).performedBy(actor).build();
                ev.setTenantId(tenantId);
                sampleEventRepository.save(ev);
                notifyDoctor(tenantId, t, LabNotificationType.SAMPLE_REJECTED,
                        "External lab rejected sample: " + t.getLabService().getServiceName(),
                        t.getRejectionReason(), false, actor);
            } else if (t.getSampleStatus() == SampleTrackingStatus.DISPATCHED) {
                t.setSampleStatus(SampleTrackingStatus.RECEIVED_EXTERNAL);
                t.setExternalReceivedAt(now);
                if (t.getStatus() == TestStatus.PENDING) {
                    t.setStatus(TestStatus.IN_PROGRESS);
                    t.setStartedAt(now);
                    logTestStatus(t, TestStatus.PENDING, TestStatus.IN_PROGRESS, actor, "Received at " + batch.getPartner().getName());
                }
                labTestRepository.save(t);
                LabSampleEvent ev = LabSampleEvent.builder()
                        .labTest(t).dispatchBatch(batch).status(SampleTrackingStatus.RECEIVED_EXTERNAL)
                        .barcode(t.getSpecimenBarcode()).location(batch.getPartner().getName())
                        .notes("Acknowledged by " + ackName + (extRef != null ? " · Ref " + extRef : ""))
                        .performedBy(actor).build();
                ev.setTenantId(tenantId);
                sampleEventRepository.save(ev);
            }
        }
        labAuditService.record(tenantId, "DISPATCH_BATCH", batch.getId(), "BATCH_ACKNOWLEDGE",
                "External lab acknowledged batch " + batch.getBatchNumber() + " (" + ackName + ")", null, mapBatch(batch));
        return mapBatch(batch);
    }

    // ─── Immutable Report Versioning, Verification & Critical Alerts ──────────

    @Transactional
    public Map<String, Object> createReportVersion(Long labTestId, MultipartFile file,
                                                    String sourceType, String summaryNotes,
                                                    String structuredResultsJson, String externalReportRef,
                                                    Boolean isCritical, String criticalNotes,
                                                    String correctionReason) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        LabTest test = labTestRepository.findByIdAndTenantId(labTestId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", labTestId));

        if (test.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot process sample for a cancelled lab test.");
        }

        if (test.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot upload a report for a cancelled test.");
        }

        // Ensure test is at least IN_PROGRESS so document upload succeeds
        if (test.getStatus() == TestStatus.PENDING) {
            test.setStatus(TestStatus.IN_PROGRESS);
            test.setStartedAt(LocalDateTime.now());
            labTestRepository.save(test);
            logTestStatus(test, TestStatus.PENDING, TestStatus.IN_PROGRESS, actor, "Moved to IN_PROGRESS on report upload");
        }

        LabDocument uploadedDoc = null;
        if (file != null && !file.isEmpty()) {
            var docResp = labTestService.uploadDocument(labTestId, file);
            uploadedDoc = test.getDocuments().stream()
                    .filter(d -> d.getId().equals(docResp.getId()))
                    .findFirst().orElse(null);
            // Reload reference safely if not yet in collection
            if (uploadedDoc == null) {
                test = labTestRepository.findByIdAndTenantId(labTestId, tenantId).orElseThrow();
                uploadedDoc = test.getDocuments().stream()
                        .filter(d -> d.getId().equals(docResp.getId()))
                        .findFirst().orElse(null);
            }
        }

        Optional<LabReportVersion> latestOpt = reportVersionRepository
                .findTopByLabTestIdAndTenantIdOrderByVersionNumberDesc(labTestId, tenantId);
        int nextVer = latestOpt.map(v -> v.getVersionNumber() + 1).orElse(1);
        boolean isCorrection = (nextVer > 1 && correctionReason != null && !correctionReason.isBlank());

        if (latestOpt.isPresent()) {
            LabReportVersion prev = latestOpt.get();
            prev.setCurrent(false);
            reportVersionRepository.save(prev);
        }

        boolean crit = Boolean.TRUE.equals(isCritical);
        LabReportStatus repStatus = isCorrection ? LabReportStatus.CORRECTED : LabReportStatus.PENDING_VERIFICATION;
        LabReportVersion version = LabReportVersion.builder()
                .labTest(test)
                .versionNumber(nextVer)
                .status(repStatus)
                .sourceType(clean(sourceType) != null ? sourceType.trim().toUpperCase()
                        : ("OUTSOURCED".equalsIgnoreCase(test.getFulfillmentType()) ? "EXTERNAL_PDF" : "IN_HOUSE"))
                .summaryNotes(clean(summaryNotes))
                .structuredResultsJson(clean(structuredResultsJson))
                .document(uploadedDoc)
                .externalReportRef(clean(externalReportRef))
                .critical(crit)
                .criticalNotes(clean(criticalNotes))
                .correctionReason(clean(correctionReason))
                .current(true)
                .createdBy(actor)
                .build();
        version.setTenantId(tenantId);
        version = reportVersionRepository.save(version);

        // Save summary row in lab_results if none exist yet so legacy COMPLETED check passes cleanly
        if (!labResultRepository.existsByLabTestId(test.getId()) && (summaryNotes != null && !summaryNotes.isBlank() || uploadedDoc != null)) {
            LabResult lr = LabResult.builder()
                    .labTest(test)
                    .parameterName(isCorrection ? "Corrected Report Summary (v" + nextVer + ")" : "Report Summary")
                    .resultValue(clean(summaryNotes) != null ? summaryNotes.trim() : "External report attached (" + uploadedDoc.getFileName() + ")")
                    .observations(clean(criticalNotes))
                    .isCritical(crit)
                    .resultFlag(crit ? ResultFlag.CRITICAL_HIGH : ResultFlag.NORMAL)
                    .enteredBy(actor)
                    .build();
            lr.setTenantId(tenantId);
            labResultRepository.save(lr);
        }

        test.setCurrentReportVersionId(version.getId());
        test.setReportStatus(repStatus);
        if (crit) {
            test.setHasCriticalResult(true);
            test.setCriticalAcknowledged(false);
        }
        test = labTestRepository.save(test);

        String titlePrefix = crit ? "CRITICAL RESULT" : (isCorrection ? "Corrected Report" : "Report Received");
        notifyDoctor(tenantId, test,
                crit ? LabNotificationType.CRITICAL_RESULT : LabNotificationType.REPORT_READY,
                titlePrefix + ": " + test.getLabService().getServiceName() + " (v" + nextVer + ")",
                (crit && criticalNotes != null ? criticalNotes + " · " : "")
                        + (isCorrection ? ("Correction reason: " + correctionReason) : (summaryNotes != null ? summaryNotes : "Ready for review.")),
                crit, actor);

        labAuditService.record(tenantId, "LAB_REPORT", version.getId(),
                isCorrection ? "REPORT_CORRECTED" : "REPORT_UPLOADED",
                "Report v" + nextVer + " for " + test.getLabService().getServiceName() + (crit ? " [CRITICAL]" : ""),
                null, mapReportVersion(version));

        return mapReportVersion(version);
    }

    @Transactional
    public Map<String, Object> verifyReport(Long labTestId, Long versionId) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        LabTest test = labTestRepository.findByIdAndTenantId(labTestId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", labTestId));

        if (test.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot process sample for a cancelled lab test.");
        }
        LabReportVersion version = reportVersionRepository.findByIdAndTenantId(versionId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabReportVersion", "id", versionId));
        if (!version.getLabTest().getId().equals(labTestId)) {
            throw new IllegalArgumentException("Report version does not belong to this lab test.");
        }

        LocalDateTime now = LocalDateTime.now();
        if (version.getStatus() != LabReportStatus.CORRECTED) {
            version.setStatus(LabReportStatus.VERIFIED);
        }
        version.setVerifiedBy(actor);
        version.setVerifiedAt(now);
        version = reportVersionRepository.save(version);

        test.setReportStatus(version.getStatus());
        test.setCurrentReportVersionId(version.getId());
        if (test.getStatus() != TestStatus.COMPLETED) {
            TestStatus prev = test.getStatus();
            test.setStatus(TestStatus.COMPLETED);
            test.setCompletedAt(now);
            logTestStatus(test, prev, TestStatus.COMPLETED, actor, "Report v" + version.getVersionNumber() + " verified");
        }
        if (test.getSampleStatus() != SampleTrackingStatus.COMPLETED) {
            test.setSampleStatus(SampleTrackingStatus.COMPLETED);
            LabSampleEvent ev = LabSampleEvent.builder()
                    .labTest(test).dispatchBatch(test.getDispatchBatch()).status(SampleTrackingStatus.COMPLETED)
                    .barcode(test.getSpecimenBarcode()).notes("Report v" + version.getVersionNumber() + " verified by " + actor.getFullName())
                    .performedBy(actor).build();
            ev.setTenantId(tenantId);
            sampleEventRepository.save(ev);
        }
        labTestRepository.save(test);

        notifyDoctor(tenantId, test, LabNotificationType.REPORT_READY,
                "Verified report ready: " + test.getLabService().getServiceName() + " (v" + version.getVersionNumber() + ")",
                "Verified by " + actor.getFullName(), version.isCritical(), actor);

        labAuditService.record(tenantId, "LAB_REPORT", version.getId(), "REPORT_VERIFIED",
                "Verified report v" + version.getVersionNumber() + " for " + test.getLabService().getServiceName(),
                null, mapReportVersion(version));

        return mapReportVersion(version);
    }

    @Transactional
    public Map<String, Object> acknowledgeCritical(Long labTestId, Long versionId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        LabTest test = labTestRepository.findByIdAndTenantId(labTestId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabTest", "id", labTestId));

        if (test.getStatus() == TestStatus.CANCELLED) {
            throw new InvalidStateTransitionException("Cannot process sample for a cancelled lab test.");
        }
        LabReportVersion version = reportVersionRepository.findByIdAndTenantId(versionId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabReportVersion", "id", versionId));
        String notes = clean(asStr(req.get("notes")));
        LocalDateTime now = LocalDateTime.now();

        version.setCriticalAcknowledgedBy(actor);
        version.setCriticalAcknowledgedAt(now);
        version.setCriticalAckNotes(notes);
        version = reportVersionRepository.save(version);

        test.setCriticalAcknowledged(true);
        labTestRepository.save(test);

        labAuditService.record(tenantId, "LAB_REPORT", version.getId(), "CRITICAL_ACK",
                "Critical result acknowledged for " + test.getLabService().getServiceName() + " by " + actor.getFullName(),
                null, Map.of("notes", notes != null ? notes : ""));
        return mapReportVersion(version);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listReportVersions(Long labTestId) {
        Long tenantId = requireTenantId();
        return reportVersionRepository.findByLabTestIdAndTenantIdOrderByVersionNumberDesc(labTestId, tenantId)
                .stream().map(this::mapReportVersion).toList();
    }

    // ─── Notifications ────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listNotifications(boolean mineOnly) {
        Long tenantId = requireTenantId();
        List<LabNotification> list;
        if (mineOnly) {
            User actor = getAuthenticatedUser();
            list = notificationRepository.findTop100ByTenantIdAndRecipientUserIdOrderByCreatedAtDesc(tenantId, actor.getId());
        } else {
            list = notificationRepository.findTop100ByTenantIdOrderByCreatedAtDesc(tenantId);
        }
        return list.stream().map(this::mapNotification).toList();
    }

    @Transactional
    public Map<String, Object> acknowledgeNotification(Long notifId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        LabNotification n = notificationRepository.findByIdAndTenantId(notifId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabNotification", "id", notifId));
        LocalDateTime now = LocalDateTime.now();
        n.setRead(true);
        n.setReadAt(now);
        n.setAcknowledgedBy(actor);
        n.setAcknowledgedAt(now);
        n.setAcknowledgementNotes(clean(asStr(req.get("notes"))));
        n = notificationRepository.save(n);

        if (n.isCritical() && n.getLabTest() != null) {
            LabTest t = n.getLabTest();
            t.setCriticalAcknowledged(true);
            labTestRepository.save(t);
        }
        return mapNotification(n);
    }

    // ─── Vendor Billing & Reconciliation ──────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listUnbilledVendorTests(Long partnerId) {
        Long tenantId = requireTenantId();
        LocalDateTime now = LocalDateTime.now();
        return labTestRepository.findByTenantIdOrderByTestDateDescCreatedAtDesc(tenantId).stream()
                .filter(this::isVendorBillable)
                .filter(t -> t.getVendorInvoiceItemId() == null)
                .filter(t -> partnerId == null || (t.getPartner() != null && partnerId.equals(t.getPartner().getId())))
                .map(t -> mapWorkflowTest(t, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listVendorInvoices(Long partnerId, String status) {
        Long tenantId = requireTenantId();
        List<ExternalLabVendorInvoice> list;
        if (partnerId != null) {
            list = vendorInvoiceRepository.findByTenantIdAndPartnerIdOrderByCreatedAtDesc(tenantId, partnerId);
        } else if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            list = vendorInvoiceRepository.findByTenantIdAndStatusOrderByCreatedAtDesc(tenantId, VendorInvoiceStatus.valueOf(status.toUpperCase()));
        } else {
            list = vendorInvoiceRepository.findByTenantIdOrderByCreatedAtDesc(tenantId);
        }
        return list.stream().map(this::mapVendorInvoice).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getVendorBillingSummary() {
        Long tenantId = requireTenantId();
        List<ExternalLabVendorInvoice> invoices = vendorInvoiceRepository.findByTenantIdOrderByCreatedAtDesc(tenantId);
        BigDecimal totalInvoiced = BigDecimal.ZERO;
        BigDecimal totalPaid = BigDecimal.ZERO;
        BigDecimal totalOutstanding = BigDecimal.ZERO;
        Map<String, Map<String, Object>> byPartner = new LinkedHashMap<>();

        for (ExternalLabVendorInvoice inv : invoices) {
            if (inv.getStatus() == VendorInvoiceStatus.CANCELLED) continue;
            totalInvoiced = totalInvoiced.add(inv.getTotalAmount());
            totalPaid = totalPaid.add(inv.getPaidAmount());
            totalOutstanding = totalOutstanding.add(inv.getOutstandingAmount());
            String pKey = String.valueOf(inv.getPartner().getId());
            Map<String, Object> row = byPartner.computeIfAbsent(pKey, k -> {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("partnerId", inv.getPartner().getId());
                rm.put("partnerName", inv.getPartner().getName());
                rm.put("invoiceCount", 0);
                rm.put("totalInvoiced", BigDecimal.ZERO);
                rm.put("totalPaid", BigDecimal.ZERO);
                rm.put("totalOutstanding", BigDecimal.ZERO);
                return rm;
            });
            row.put("invoiceCount", ((Integer) row.get("invoiceCount")) + 1);
            row.put("totalInvoiced", ((BigDecimal) row.get("totalInvoiced")).add(inv.getTotalAmount()));
            row.put("totalPaid", ((BigDecimal) row.get("totalPaid")).add(inv.getPaidAmount()));
            row.put("totalOutstanding", ((BigDecimal) row.get("totalOutstanding")).add(inv.getOutstandingAmount()));
        }

        BigDecimal unbilledEstimate = labTestRepository.findByTenantIdOrderByTestDateDescCreatedAtDesc(tenantId).stream()
                .filter(this::isVendorBillable)
                .filter(t -> t.getVendorInvoiceItemId() == null)
                .map(t -> t.getPurchaseCost() != null ? t.getPurchaseCost() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalInvoiced", totalInvoiced);
        m.put("totalPaid", totalPaid);
        m.put("totalOutstanding", totalOutstanding);
        m.put("unbilledEstimate", unbilledEstimate);
        m.put("byPartner", new ArrayList<>(byPartner.values()));
        return m;
    }

    @Transactional
    public Map<String, Object> createVendorInvoice(Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        Long partnerId = asLong(req.get("partnerId"));
        if (partnerId == null) throw new IllegalArgumentException("partnerId is required.");
        ExternalLabPartner partner = partnerRepository.findByIdAndTenantId(partnerId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", partnerId));

        List<Long> testIds = asLongList(req.get("labTestIds"));
        if (testIds.isEmpty()) throw new IllegalArgumentException("Select at least one unbilled outsourced test.");

        List<LabTest> tests = labTestRepository.findByTenantIdAndIdIn(tenantId, testIds);
        if (tests.size() != testIds.size()) throw new ResourceNotFoundException("LabTest", "ids", testIds.toString());

        for (LabTest t : tests) {
            if (!isVendorBillable(t)) {
                throw new IllegalArgumentException("Test '" + t.getLabService().getServiceName() + "' is not vendor-billable (must be outsourced, hospital-collects, not cancelled).");
            }
            if (t.getPartner() == null || !t.getPartner().getId().equals(partnerId)) {
                throw new IllegalArgumentException("Test '" + t.getLabService().getServiceName() + "' belongs to a different partner lab.");
            }
            if (vendorInvoiceItemRepository.existsByLabTestId(t.getId())) {
                throw new DuplicateResourceException("ExternalLabVendorInvoiceItem", "labTestId", String.valueOf(t.getId()));
            }
        }

        String datePart = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        long seq = vendorInvoiceRepository.countByTenantId(tenantId) + 1;
        String invNum = "VINV-" + datePart + "-" + String.format("%04d", seq)
                + "-" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();

        LocalDate invDate = req.get("invoiceDate") != null && !String.valueOf(req.get("invoiceDate")).isBlank()
                ? LocalDate.parse(String.valueOf(req.get("invoiceDate"))) : LocalDate.now();
        int terms = partner.getPaymentTermsDays() != null ? partner.getPaymentTermsDays() : 30;
        LocalDate dueDate = req.get("dueDate") != null && !String.valueOf(req.get("dueDate")).isBlank()
                ? LocalDate.parse(String.valueOf(req.get("dueDate"))) : invDate.plusDays(terms);

        ExternalLabVendorInvoice inv = ExternalLabVendorInvoice.builder()
                .invoiceNumber(invNum)
                .vendorInvoiceRef(clean(asStr(req.get("vendorInvoiceRef"))))
                .partner(partner)
                .invoiceDate(invDate)
                .dueDate(dueDate)
                .status(VendorInvoiceStatus.SUBMITTED)
                .notes(clean(asStr(req.get("notes"))))
                .createdBy(actor)
                .build();
        inv.setTenantId(tenantId);
        inv = vendorInvoiceRepository.save(inv);

        BigDecimal total = BigDecimal.ZERO;
        @SuppressWarnings("unchecked")
        Map<String, Object> costOverrides = req.get("costOverrides") instanceof Map<?, ?> cm
                ? (Map<String, Object>) cm : Collections.emptyMap();

        for (LabTest t : tests) {
            BigDecimal override = asBigDecimal(costOverrides.get(String.valueOf(t.getId())));
            BigDecimal cost = override != null ? override : (t.getPurchaseCost() != null ? t.getPurchaseCost() : BigDecimal.ZERO);
            if (cost.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Vendor purchase cost cannot be negative.");
            }
            ExternalLabVendorInvoiceItem item = ExternalLabVendorInvoiceItem.builder()
                    .vendorInvoice(inv)
                    .labTest(t)
                    .partner(partner)
                    .testName(t.getLabService().getServiceName())
                    .purchaseCost(cost)
                    .patientChargedAmount(t.getBilledPrice() != null ? t.getBilledPrice() : BigDecimal.ZERO)
                    .billingResponsibility(t.getBillingResponsibility())
                    .build();
            item.setTenantId(tenantId);
            item = vendorInvoiceItemRepository.save(item);
            inv.getItems().add(item);

            t.setVendorInvoiceItemId(item.getId());
            if (override != null) t.setPurchaseCost(override);
            labTestRepository.save(t);
            total = total.add(cost);
        }

        inv.setTotalAmount(total);
        inv.setPaidAmount(BigDecimal.ZERO);
        inv.setOutstandingAmount(total);
        inv.setStatus(total.compareTo(BigDecimal.ZERO) == 0 ? VendorInvoiceStatus.PAID : VendorInvoiceStatus.SUBMITTED);
        inv = vendorInvoiceRepository.save(inv);

        labAuditService.record(tenantId, "VENDOR_INVOICE", inv.getId(), "VENDOR_INVOICE_CREATE",
                "Created vendor invoice " + invNum + " for " + partner.getName() + " (₹" + total + ", " + tests.size() + " tests)",
                null, mapVendorInvoice(inv));
        return mapVendorInvoice(inv);
    }

    @Transactional
    public Map<String, Object> recordVendorPayment(Long invoiceId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        User actor = getAuthenticatedUser();
        ExternalLabVendorInvoice inv = vendorInvoiceRepository.findByIdAndTenantId(invoiceId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabVendorInvoice", "id", invoiceId));
        if (inv.getStatus() == VendorInvoiceStatus.CANCELLED) {
            throw new IllegalArgumentException("Cannot pay a cancelled vendor invoice.");
        }
        BigDecimal amount = asBigDecimal(req.get("amount"));
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Payment amount must be greater than zero.");
        }
        if (amount.compareTo(inv.getOutstandingAmount()) > 0) {
            throw new IllegalArgumentException("Payment amount (₹" + amount + ") exceeds outstanding balance (₹" + inv.getOutstandingAmount() + ").");
        }
        PaymentMethod method = PaymentMethod.valueOf(reqStr(req, "paymentMethod", "paymentMethod is required.").toUpperCase());
        LocalDate payDate = req.get("paymentDate") != null && !String.valueOf(req.get("paymentDate")).isBlank()
                ? LocalDate.parse(String.valueOf(req.get("paymentDate"))) : LocalDate.now();

        ExternalLabVendorPayment pay = ExternalLabVendorPayment.builder()
                .vendorInvoice(inv)
                .amount(amount)
                .paymentDate(payDate)
                .paymentMethod(method)
                .referenceNumber(clean(asStr(req.get("referenceNumber"))))
                .remarks(clean(asStr(req.get("remarks"))))
                .recordedBy(actor)
                .build();
        pay.setTenantId(tenantId);
        vendorPaymentRepository.save(pay);
        inv.getPayments().add(pay);

        BigDecimal newPaid = inv.getPaidAmount().add(amount);
        BigDecimal newOut = inv.getTotalAmount().subtract(newPaid).max(BigDecimal.ZERO);
        inv.setPaidAmount(newPaid);
        inv.setOutstandingAmount(newOut);
        inv.setStatus(newOut.compareTo(BigDecimal.ZERO) == 0 ? VendorInvoiceStatus.PAID : VendorInvoiceStatus.PARTIALLY_PAID);
        inv = vendorInvoiceRepository.save(inv);

        labAuditService.record(tenantId, "VENDOR_PAYMENT", pay.getId(), "VENDOR_PAYMENT_RECORDED",
                "Paid ₹" + amount + " to " + inv.getPartner().getName() + " for " + inv.getInvoiceNumber(),
                null, Map.of("amount", amount, "method", method.name(), "outstanding", newOut));
        return mapVendorInvoice(inv);
    }

    // ─── Internal Helpers ─────────────────────────────────────────────────────

    private void syncBillingOnRoutingChange(LabTest test, BillingItem linkedItem, Long tenantId) {
        boolean shouldBill = !"EXTERNAL".equalsIgnoreCase(test.getFulfillmentType())
                && test.getBillingResponsibility() != LabBillingResponsibility.DIRECT_PATIENT_PAY
                && !Boolean.TRUE.equals(test.getPackageCovered())
                && test.getBilledPrice() != null
                && test.getBilledPrice().compareTo(BigDecimal.ZERO) > 0;

        String desc = test.getLabService().getServiceName()
                + ("OUTSOURCED".equalsIgnoreCase(test.getFulfillmentType()) && test.getPartnerLabName() != null
                        ? " (Outsourced: " + test.getPartnerLabName() + ")" : "");

        if (linkedItem != null) {
            Billing billing = linkedItem.getBilling();
            BigDecimal oldAmt = linkedItem.getAmount() != null ? linkedItem.getAmount() : BigDecimal.ZERO;
            if (!shouldBill) {
                billing.getItems().remove(linkedItem);
                test.setBillingItemId(null);
                billing.setTotalAmount(billing.getTotalAmount().subtract(oldAmt).max(BigDecimal.ZERO));
            } else {
                linkedItem.setDescription(desc);
                linkedItem.setAmount(test.getBilledPrice());
                billing.setTotalAmount(billing.getTotalAmount().subtract(oldAmt).add(test.getBilledPrice()).max(BigDecimal.ZERO));
                billingItemRepository.save(linkedItem);
            }
            recalcBilling(billing);
            billingRepository.save(billing);
            return;
        }

        if (shouldBill) {
            Billing target = findTargetBilling(test, tenantId);
            BillingItem item = BillingItem.builder()
                    .billing(target)
                    .description(desc)
                    .amount(test.getBilledPrice())
                    .quantity(1)
                    .itemType(BillingItemType.LAB)
                    .build();
            target.getItems().add(item);
            target.setTotalAmount((target.getTotalAmount() != null ? target.getTotalAmount() : BigDecimal.ZERO).add(test.getBilledPrice()));
            recalcBilling(target);
            target = billingRepository.save(target);
            // Capture the newly saved item id
            BillingItem saved = target.getItems().stream()
                    .filter(i -> i.getItemType() == BillingItemType.LAB && desc.equals(i.getDescription())
                            && i.getAmount().compareTo(test.getBilledPrice()) == 0)
                    .reduce((a, b) -> b).orElse(null);
            if (saved != null) test.setBillingItemId(saved.getId());
        }
    }

    private Billing findTargetBilling(LabTest test, Long tenantId) {
        LabPrescription rx = test.getLabPrescription();
        Patient patient = rx.getPatient();
        // Check active IPD admission first
        Optional<IpdAdmission> activeIpd = ipdAdmissionRepository.findByStatusAndTenantId(AdmissionStatus.ADMITTED, tenantId)
                .stream().filter(a -> a.getPatient().getId().equals(patient.getId())).findFirst();
        if (activeIpd.isPresent()) {
            Optional<Billing> ipdBill = billingRepository.findByIpdAdmissionIdAndTenantId(activeIpd.get().getId(), tenantId);
            if (ipdBill.isPresent()) {
                test.setBillingContext("IPD");
                return ipdBill.get();
            }
        }
        if (rx.getAppointment() != null) {
            Optional<Billing> opdBill = billingRepository.findByAppointmentIdAndTenantId(rx.getAppointment().getId(), tenantId);
            if (opdBill.isPresent()) {
                test.setBillingContext("OPD");
                return opdBill.get();
            }
        }
        test.setBillingContext("WALK_IN");
        Billing nb = Billing.builder()
                .patient(patient)
                .appointment(rx.getAppointment())
                .invoiceNumber("INV-LAB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .totalAmount(BigDecimal.ZERO)
                .netAmount(BigDecimal.ZERO)
                .paymentStatus(PaymentStatus.PENDING)
                .build();
        nb.setTenantId(tenantId);
        return billingRepository.save(nb);
    }

    private void recalcBilling(Billing b) {
        BigDecimal total = b.getTotalAmount() != null ? b.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal disc = b.getDiscount() != null ? b.getDiscount() : BigDecimal.ZERO;
        BigDecimal tax = b.getTax() != null ? b.getTax() : BigDecimal.ZERO;
        BigDecimal ins = b.getInsuranceAdjustment() != null ? b.getInsuranceAdjustment() : BigDecimal.ZERO;
        BigDecimal net = total.subtract(disc).add(tax).subtract(ins).max(BigDecimal.ZERO);
        b.setNetAmount(net);
        BigDecimal paid = b.getPaidAmount() != null ? b.getPaidAmount() : BigDecimal.ZERO;
        if (net.compareTo(BigDecimal.ZERO) > 0 && paid.compareTo(net) >= 0) {
            b.setPaymentStatus(PaymentStatus.PAID);
        } else if (paid.compareTo(BigDecimal.ZERO) > 0) {
            b.setPaymentStatus(PaymentStatus.PARTIAL);
        } else {
            b.setPaymentStatus(PaymentStatus.PENDING);
        }
    }

    private boolean isVendorBillable(LabTest t) {
        return "OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType())
                && t.getBillingResponsibility() != LabBillingResponsibility.DIRECT_PATIENT_PAY
                && t.getStatus() != TestStatus.CANCELLED
                && t.getPartner() != null;
    }

    private boolean isOverdue(LabTest t, LocalDateTime now) {
        if (t.getStatus() == TestStatus.COMPLETED || t.getStatus() == TestStatus.CANCELLED) return false;
        if (t.getExpectedReportAt() == null) return false;
        return now.isAfter(t.getExpectedReportAt());
    }

    private void logTestStatus(LabTest t, TestStatus prev, TestStatus next, User actor, String reason) {
        LabTestStatusLog logEntry = LabTestStatusLog.builder()
                .labTest(t).previousStatus(prev).newStatus(next).changedBy(actor).reason(reason).build();
        logEntry.setTenantId(t.getTenantId());
        labTestStatusLogRepository.save(logEntry);
    }

    private void notifyDoctor(Long tenantId, LabTest test, LabNotificationType type,
                              String title, String message, boolean critical, User fallbackActor) {
        User doctorUser = (test.getLabPrescription() != null && test.getLabPrescription().getDoctor() != null)
                ? test.getLabPrescription().getDoctor().getUser() : null;
        LabNotification n = LabNotification.builder()
                .recipientUser(doctorUser)
                .recipientRole(doctorUser != null ? "ROLE_DOCTOR" : "ROLE_LAB_STAFF")
                .labTest(test)
                .type(type)
                .title(title != null && title.length() > 200 ? title.substring(0, 200) : title)
                .message(message)
                .critical(critical)
                .build();
        n.setTenantId(tenantId);
        notificationRepository.save(n);
    }

    private String generateBarcode(LabService svc) {
        String codePrefix = svc != null && svc.getServiceCode() != null
                ? svc.getServiceCode().replaceAll("[^A-Za-z0-9]", "") : "LAB";
        return "SMP-" + codePrefix.substring(0, Math.min(8, codePrefix.length()))
                + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    // ─── Mappers ──────────────────────────────────────────────────────────────

    private Map<String, Object> mapWorkflowTest(LabTest t, LocalDateTime now) {
        Patient p = t.getLabPrescription() != null ? t.getLabPrescription().getPatient() : null;
        Doctor d = t.getLabPrescription() != null ? t.getLabPrescription().getDoctor() : null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("labServiceId", t.getLabService() != null ? t.getLabService().getId() : null);
        m.put("serviceName", t.getLabService() != null ? t.getLabService().getServiceName() : null);
        m.put("serviceCode", t.getLabService() != null ? t.getLabService().getServiceCode() : null);
        m.put("category", t.getLabService() != null && t.getLabService().getCategory() != null ? t.getLabService().getCategory().name() : null);
        m.put("patientId", p != null ? p.getId() : null);
        m.put("patientName", p != null ? ((p.getFirstName() != null ? p.getFirstName() : "") + (p.getLastName() != null ? " " + p.getLastName() : "")).trim() : null);
        m.put("patientCode", p != null ? p.getPatientCode() : null);
        m.put("doctorName", d != null && d.getUser() != null ? d.getUser().getFullName() : null);
        m.put("status", t.getStatus() != null ? t.getStatus().name() : "PENDING");
        m.put("testDate", t.getTestDate());
        m.put("specimenBarcode", t.getSpecimenBarcode());
        m.put("fulfillmentType", t.getFulfillmentType() != null ? t.getFulfillmentType() : "IN_HOUSE");
        m.put("partnerId", t.getPartner() != null ? t.getPartner().getId() : null);
        m.put("partnerLabName", t.getPartnerLabName());
        m.put("routingSource", t.getRoutingSource());
        m.put("billingResponsibility", t.getBillingResponsibility() != null ? t.getBillingResponsibility().name() : "HOSPITAL_COLLECTS");
        m.put("billedPrice", t.getBilledPrice());
        m.put("purchaseCost", t.getPurchaseCost());
        m.put("expectedTatHours", t.getExpectedTatHours());
        m.put("expectedReportAt", t.getExpectedReportAt());
        m.put("overdue", isOverdue(t, now));
        m.put("sampleStatus", t.getSampleStatus() != null ? t.getSampleStatus().name() : "PENDING_COLLECTION");
        m.put("sampleCollectedAt", t.getSampleCollectedAt());
        m.put("dispatchedAt", t.getDispatchedAt());
        m.put("externalReceivedAt", t.getExternalReceivedAt());
        m.put("rejectedAt", t.getRejectedAt());
        m.put("rejectionReason", t.getRejectionReason());
        m.put("recollectionCount", t.getRecollectionCount() != null ? t.getRecollectionCount() : 0);
        m.put("dispatchBatchId", t.getDispatchBatch() != null ? t.getDispatchBatch().getId() : null);
        m.put("dispatchBatchNumber", t.getDispatchBatch() != null ? t.getDispatchBatch().getBatchNumber() : null);
        m.put("currentReportVersionId", t.getCurrentReportVersionId());
        m.put("reportStatus", t.getReportStatus() != null ? t.getReportStatus().name() : null);
        m.put("hasCriticalResult", Boolean.TRUE.equals(t.getHasCriticalResult()));
        m.put("criticalAcknowledged", Boolean.TRUE.equals(t.getCriticalAcknowledged()));
        m.put("billingItemId", t.getBillingItemId());
        m.put("billingContext", t.getBillingContext());
        m.put("packageCovered", Boolean.TRUE.equals(t.getPackageCovered()));
        m.put("packageExclusionNote", t.getPackageExclusionNote());
        m.put("refundedAmount", t.getRefundedAmount());
        m.put("vendorInvoiceItemId", t.getVendorInvoiceItemId());
        m.put("createdAt", t.getCreatedAt());
        m.put("completedAt", t.getCompletedAt());
        return m;
    }

    private Map<String, Object> mapBatch(SampleDispatchBatch b) {
        List<LabTest> tests = labTestRepository.findByDispatchBatchIdAndTenantIdOrderByIdAsc(b.getId(), b.getTenantId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.getId());
        m.put("batchNumber", b.getBatchNumber());
        m.put("partnerId", b.getPartner().getId());
        m.put("partnerName", b.getPartner().getName());
        m.put("status", b.getStatus().name());
        m.put("courierName", b.getCourierName());
        m.put("courierTrackingNo", b.getCourierTrackingNo());
        m.put("dispatchedByName", b.getDispatchedBy() != null ? b.getDispatchedBy().getFullName() : null);
        m.put("dispatchedAt", b.getDispatchedAt());
        m.put("acknowledgedByExternalName", b.getAcknowledgedByExternalName());
        m.put("acknowledgedAt", b.getAcknowledgedAt());
        m.put("externalReferenceNo", b.getExternalReferenceNo());
        m.put("notes", b.getNotes());
        m.put("sampleCount", tests.size());
        m.put("createdAt", b.getCreatedAt());
        LocalDateTime now = LocalDateTime.now();
        m.put("tests", tests.stream().map(t -> mapWorkflowTest(t, now)).toList());
        return m;
    }

    private Map<String, Object> mapReportVersion(LabReportVersion v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", v.getId());
        m.put("labTestId", v.getLabTest().getId());
        m.put("versionNumber", v.getVersionNumber());
        m.put("status", v.getStatus().name());
        m.put("sourceType", v.getSourceType());
        m.put("summaryNotes", v.getSummaryNotes());
        m.put("structuredResultsJson", v.getStructuredResultsJson());
        m.put("documentId", v.getDocument() != null ? v.getDocument().getId() : null);
        m.put("documentName", v.getDocument() != null ? v.getDocument().getFileName() : null);
        m.put("documentUrl", v.getDocument() != null ? "/api/lab-tests/documents/" + v.getDocument().getId() + "/download" : null);
        m.put("externalReportRef", v.getExternalReportRef());
        m.put("critical", v.isCritical());
        m.put("criticalNotes", v.getCriticalNotes());
        m.put("correctionReason", v.getCorrectionReason());
        m.put("current", v.isCurrent());
        m.put("createdByName", v.getCreatedBy() != null ? v.getCreatedBy().getFullName() : null);
        m.put("createdAt", v.getCreatedAt());
        m.put("verifiedByName", v.getVerifiedBy() != null ? v.getVerifiedBy().getFullName() : null);
        m.put("verifiedAt", v.getVerifiedAt());
        m.put("criticalAcknowledgedByName", v.getCriticalAcknowledgedBy() != null ? v.getCriticalAcknowledgedBy().getFullName() : null);
        m.put("criticalAcknowledgedAt", v.getCriticalAcknowledgedAt());
        m.put("criticalAckNotes", v.getCriticalAckNotes());
        return m;
    }

    private Map<String, Object> mapNotification(LabNotification n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.getId());
        m.put("labTestId", n.getLabTest() != null ? n.getLabTest().getId() : null);
        m.put("type", n.getType().name());
        m.put("title", n.getTitle());
        m.put("message", n.getMessage());
        m.put("critical", n.isCritical());
        m.put("read", n.isRead());
        m.put("acknowledgedAt", n.getAcknowledgedAt());
        m.put("acknowledgedByName", n.getAcknowledgedBy() != null ? n.getAcknowledgedBy().getFullName() : null);
        m.put("acknowledgementNotes", n.getAcknowledgementNotes());
        m.put("createdAt", n.getCreatedAt());
        return m;
    }

    private Map<String, Object> mapVendorInvoice(ExternalLabVendorInvoice inv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", inv.getId());
        m.put("invoiceNumber", inv.getInvoiceNumber());
        m.put("vendorInvoiceRef", inv.getVendorInvoiceRef());
        m.put("partnerId", inv.getPartner().getId());
        m.put("partnerName", inv.getPartner().getName());
        m.put("invoiceDate", inv.getInvoiceDate());
        m.put("dueDate", inv.getDueDate());
        m.put("totalAmount", inv.getTotalAmount());
        m.put("paidAmount", inv.getPaidAmount());
        m.put("outstandingAmount", inv.getOutstandingAmount());
        m.put("status", inv.getStatus().name());
        m.put("notes", inv.getNotes());
        m.put("createdByName", inv.getCreatedBy() != null ? inv.getCreatedBy().getFullName() : null);
        m.put("createdAt", inv.getCreatedAt());
        m.put("items", inv.getItems().stream().map(it -> {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("id", it.getId());
            im.put("labTestId", it.getLabTest().getId());
            im.put("testName", it.getTestName());
            im.put("purchaseCost", it.getPurchaseCost());
            im.put("patientChargedAmount", it.getPatientChargedAmount());
            im.put("billingResponsibility", it.getBillingResponsibility() != null ? it.getBillingResponsibility().name() : null);
            return im;
        }).toList());
        m.put("payments", inv.getPayments().stream().map(p -> {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("id", p.getId());
            pm.put("amount", p.getAmount());
            pm.put("paymentDate", p.getPaymentDate());
            pm.put("paymentMethod", p.getPaymentMethod().name());
            pm.put("referenceNumber", p.getReferenceNumber());
            pm.put("remarks", p.getRemarks());
            pm.put("recordedByName", p.getRecordedBy() != null ? p.getRecordedBy().getFullName() : null);
            pm.put("createdAt", p.getCreatedAt());
            return pm;
        }).toList());
        return m;
    }

    private User getAuthenticatedUser() {
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        return userRepository.findByEmailIgnoreCase(email != null ? email.trim().toLowerCase() : "")
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
    }

    private Long requireTenantId() {
        Long t = TenantContext.getTenantId();
        if (t == null) throw new IllegalStateException("Tenant context is missing.");
        return t;
    }

    private String reqStr(Map<String, Object> req, String key, String msg) {
        String v = clean(asStr(req.get(key)));
        if (v == null) throw new IllegalArgumentException(msg);
        return v;
    }
    private String asStr(Object o) { return o == null ? null : String.valueOf(o); }
    private String clean(String s) { return (s == null || s.trim().isEmpty()) ? null : s.trim(); }
    private Long asLong(Object o) {
        String s = clean(asStr(o));
        return s == null ? null : Long.parseLong(s);
    }
    private BigDecimal asBigDecimal(Object o) {
        String s = clean(asStr(o));
        return s == null ? null : new BigDecimal(s);
    }
    private List<Long> asLongList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream().filter(Objects::nonNull)
                .map(x -> Long.parseLong(String.valueOf(x).trim()))
                .distinct().collect(Collectors.toList());
    }
}
