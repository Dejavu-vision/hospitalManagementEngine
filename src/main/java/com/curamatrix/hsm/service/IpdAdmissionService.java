package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.AdmissionRequest;
import com.curamatrix.hsm.dto.response.AdmissionResponse;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.entity.HospitalService;
import com.curamatrix.hsm.enums.*;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;


@Slf4j
@Service
@RequiredArgsConstructor
public class IpdAdmissionService {

    private final IpdAdmissionRepository admissionRepository;
    private final IpdAdmissionSequenceRepository sequenceRepository;
    private final BedAllocationRepository allocationRepository;
    private final BedRepository bedRepository;
    private final PatientRepository patientRepository;
    private final DoctorRepository doctorRepository;
    private final AppointmentRepository appointmentRepository;
    private final BillingRepository billingRepository;
    private final PaymentRepository paymentRepository;
    private final BedTransferLogRepository transferLogRepository;
    private final DischargeClearanceRepository clearanceRepository;
    private final IpdBillingAuditLogRepository auditLogRepository;
    private final PreAuthRequestRepository preAuthRequestRepository;
    private final CatalogResolverService catalogResolver;
    private final TenantRepository tenantRepository;

    private String currentActor() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }


    @Transactional
    public AdmissionResponse admitPatient(AdmissionRequest request) {
        Long tenantId = TenantContext.getTenantId();

        // Validate deposit is non-negative
        if (request.getDepositAmount() != null && request.getDepositAmount().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Deposit amount cannot be negative");
        }

        // Prevent double admission
        if (admissionRepository.existsByPatientIdAndStatusAndTenantId(request.getPatientId(), AdmissionStatus.ADMITTED, tenantId)) {
            throw new DuplicateResourceException("Patient is already admitted. Please discharge before re-admitting.");
        }

        Patient patient = patientRepository.findByIdAndTenantId(request.getPatientId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", request.getPatientId()));
        Doctor doctor = doctorRepository.findByIdAndTenantId(request.getPrimaryDoctorId(), tenantId)
                .or(() -> doctorRepository.findByUserIdAndTenantId(request.getPrimaryDoctorId(), tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Doctor", "id", request.getPrimaryDoctorId()));

        Appointment opd = null;
        if (request.getOpdAppointmentId() != null) {
            opd = appointmentRepository.findByIdAndTenantId(request.getOpdAppointmentId(), tenantId).orElse(null);
        }

        Bed bed = bedRepository.findByIdAndTenantIdForUpdate(request.getBedId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", request.getBedId()));

        if (bed.getStatus() != BedStatus.AVAILABLE && bed.getStatus() != BedStatus.CLEANING) {
            throw new InvalidStateTransitionException("Bed Allocation", bed.getStatus().name(), "OCCUPIED");
        }

        // Generate proper admission number (IPD-YYYY-NNNNN)
        String admNumber = generateAdmissionNumber(tenantId);

        // Create Admission
        IpdAdmission admission = IpdAdmission.builder()
                .admissionNumber(admNumber)
                .patient(patient)
                .primaryDoctor(doctor)
                .opdAppointment(opd)
                .admissionType(request.getAdmissionType())
                .status(AdmissionStatus.ADMITTED)
                .admissionTime(LocalDateTime.now())
                .expectedDischargeTime(request.getExpectedDischargeTime())
                .admissionNotes(request.getAdmissionNotes())
                .depositAmount(request.getDepositAmount())
                .paymentMethod(request.getPaymentMethod())
                .preAuthId(request.getPreAuthId())
                .build();
        admission.setTenantId(tenantId);
        admission = admissionRepository.save(admission);

        // Allocate Bed — mark OCCUPIED and snapshot daily price
        bed.setStatus(BedStatus.OCCUPIED);
        bedRepository.save(bed);

        BedAllocation allocation = BedAllocation.builder()
                .admission(admission)
                .bed(bed)
                .startTime(LocalDateTime.now())
                .isCurrent(true)
                .dailyPriceAtTime(catalogResolver.resolveBedCharge(bed.getRoom().getRoomType(), tenantId).getPrice())
                .nursingChargeAtTime(catalogResolver.resolveOptional("NURSING_CHARGE", tenantId).map(HospitalService::getPrice).orElse(null))
                .dietChargeAtTime(catalogResolver.resolveOptional("DIET_CHARGE", tenantId).map(HospitalService::getPrice).orElse(null))
                .build();
        allocation.setTenantId(tenantId);
        allocationRepository.save(allocation);

        // Create Running IPD Bill
        Billing ipdBilling = Billing.builder()
                .ipdAdmission(admission)
                .patient(patient)
                .invoiceNumber("IPD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .totalAmount(BigDecimal.ZERO)
                .netAmount(BigDecimal.ZERO)
                .paidAmount(BigDecimal.ZERO)
                .paymentStatus(PaymentStatus.PENDING)
                .items(new ArrayList<>())
                .build();
        ipdBilling.setTenantId(tenantId);
        ipdBilling = billingRepository.save(ipdBilling);

        // Auto-post Day 1 bed charge from catalog snapshot (with ISO date + idempotency key to avoid double-billing)
        LocalDate today = LocalDate.now();
        String dateMarker = today.toString();
        BigDecimal bedRate = allocation.getDailyPriceAtTime();
        if (bedRate != null && bedRate.compareTo(BigDecimal.ZERO) > 0) {
            BillingItemType dayOneType = (bed.getRoom().getRoomType() == BedType.ICU || bed.getRoom().getRoomType() == BedType.NICU)
                    ? BillingItemType.ICU_CHARGE : BillingItemType.BED_CHARGE;
            BillingItem bedCharge = BillingItem.builder()
                    .billing(ipdBilling)
                    .description("Bed Charge - " + bed.getBedNumber() + " (Day 1 - " + dateMarker + ")")
                    .amount(bedRate)
                    .quantity(1)
                    .itemType(dayOneType)
                    .idempotencyKey("BED:" + tenantId + ":" + admission.getId() + ":" + dateMarker)
                    .sourceModule("BED_ENGINE")
                    .sourceRefId(String.valueOf(allocation.getId()))
                    .createdByName(currentActor())
                    .build();
            ipdBilling.getItems().add(bedCharge);
            ipdBilling.setTotalAmount(bedRate);
            ipdBilling.setNetAmount(bedRate);
            billingRepository.save(ipdBilling);
            log.info("Auto-posted Day 1 bed charge ₹{} for admission {}", bedRate, admNumber);
        }

        // Add deposit billing item AND immutable Payment ledger record if deposit > 0
        if (request.getDepositAmount() != null && request.getDepositAmount().compareTo(BigDecimal.ZERO) > 0) {
            BillingItem depositItem = BillingItem.builder()
                    .billing(ipdBilling)
                    .description("Initial Admission Deposit")
                    .amount(request.getDepositAmount())
                    .quantity(1)
                    .itemType(BillingItemType.DEPOSIT)
                    .idempotencyKey("INIT_DEP_ITEM:" + tenantId + ":" + admission.getId())
                    .sourceModule("MANUAL")
                    .createdByName(currentActor())
                    .build();
            ipdBilling.getItems().add(depositItem);
            ipdBilling.setPaidAmount(request.getDepositAmount());
            ipdBilling.setPaymentStatus(PaymentStatus.PARTIAL);
            billingRepository.save(ipdBilling);

            Payment initPay = Payment.builder()
                    .patient(patient)
                    .billing(ipdBilling)
                    .amount(request.getDepositAmount())
                    .method(request.getPaymentMethod() != null ? request.getPaymentMethod() : PaymentMethod.CASH)
                    .paymentType("DEPOSIT")
                    .receiptNumber("RCP-DEP-" + admNumber)
                    .notes("Initial admission deposit")
                    .idempotencyKey("INIT_DEP:" + tenantId + ":" + admission.getId())
                    .build();
            initPay.setTenantId(tenantId);
            paymentRepository.save(initPay);
        }

        // Initialize department-wise discharge clearances
        for (String dept : List.of("PHARMACY", "LABORATORY", "RADIOLOGY", "OT", "NURSING", "BILLING")) {
            DischargeClearance clr = DischargeClearance.builder()
                    .admission(admission)
                    .department(dept)
                    .status("PENDING")
                    .pendingAmount(BigDecimal.ZERO)
                    .build();
            clr.setTenantId(tenantId);
            clearanceRepository.save(clr);
        }

        IpdBillingAuditLog admAudit = IpdBillingAuditLog.builder()
                .admissionId(admission.getId())
                .billingId(ipdBilling.getId())
                .action("ADMISSION_CREATED")
                .entityType("ADMISSION")
                .entityId(admission.getId())
                .amount(bedRate)
                .details("Admitted " + patient.getFirstName() + " " + patient.getLastName()
                        + " (" + admNumber + ") to Bed " + bed.getBedNumber()
                        + " (" + bed.getRoom().getRoomType() + ")")
                .actor(currentActor())
                .build();
        admAudit.setTenantId(tenantId);
        auditLogRepository.save(admAudit);

        // Link pre-auth to this admission if provided
        if (request.getPreAuthId() != null) {
            final Long admissionId = admission.getId();
            preAuthRequestRepository.findById(request.getPreAuthId()).ifPresent(preAuth -> {
                preAuth.setAdmissionId(admissionId);
                preAuthRequestRepository.save(preAuth);
                log.info("Linked PreAuthRequest {} to Admission {}", preAuth.getId(), admissionId);
            });
        }

        log.info("Patient {} admitted with admission number {} to bed {}",
                patient.getId(), admNumber, bed.getBedNumber());

        return mapToResponse(admission, bed);
    }

    /**
     * Generates a unique admission number in the format IPD-YYYY-NNNNN.
     * Uses a pessimistic SELECT FOR UPDATE lock to prevent duplicates under concurrent load.
     */
    @Transactional
    public String generateAdmissionNumber(Long tenantId) {
        int year = LocalDate.now().getYear();
        sequenceRepository.initIfAbsent(year, tenantId);
        IpdAdmissionSequence seq = sequenceRepository.findForUpdate(year, tenantId)
                .orElseThrow(() -> new IllegalStateException("Failed to lock IPD admission sequence for tenant " + tenantId));
        seq.setLastSequence(seq.getLastSequence() + 1);
        sequenceRepository.save(seq);
        return String.format("IPD-%d-%05d", year, seq.getLastSequence());
    }

    @Transactional(readOnly = true)
    public AdmissionResponse getAdmission(Long id) {
        Long tenantId = TenantContext.getTenantId();
        IpdAdmission admission = admissionRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Admission", "id", id));

        Bed currentBed = null;
        BedAllocation alloc = allocationRepository.findByAdmissionIdAndIsCurrentTrueAndTenantId(id, tenantId).orElse(null);
        if (alloc != null) {
            currentBed = alloc.getBed();
        }

        return mapToResponse(admission, currentBed);
    }

    @Transactional(readOnly = true)
    public AdmissionResponse getAdmissionByBedId(Long bedId) {
        Long tenantId = TenantContext.getTenantId();
        BedAllocation alloc = allocationRepository.findByBedIdAndIsCurrentTrueAndTenantId(bedId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Bed Allocation", "bedId", bedId));

        return mapToResponse(alloc.getAdmission(), alloc.getBed());
    }

    @Transactional
    public AdmissionResponse dischargePatient(Long admissionId, String dischargeSummary) {
        Long tenantId = TenantContext.getTenantId();
        IpdAdmission admission = admissionRepository.findByIdAndTenantId(admissionId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Admission", "id", admissionId));

        if (admission.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new InvalidStateTransitionException("Admission", admission.getStatus().name(), "DISCHARGED");
        }

        // Close the Bed Allocation
        BedAllocation alloc = allocationRepository.findByAdmissionIdAndIsCurrentTrueAndTenantId(admissionId, tenantId).orElse(null);
        if (alloc != null) {
            alloc.setIsCurrent(false);
            alloc.setEndTime(LocalDateTime.now());
            allocationRepository.save(alloc);

            Bed bed = alloc.getBed();
            bed.setStatus(BedStatus.CLEANING);
            bedRepository.save(bed);
        }

        // Close Admission
        admission.setStatus(AdmissionStatus.DISCHARGED);
        admission.setActualDischargeTime(LocalDateTime.now());
        admission.setDischargeSummary(dischargeSummary);
        admission = admissionRepository.save(admission);

        return mapToResponse(admission, null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getActiveAdmissions(String status, String fromDate, String toDate) {
        Long tenantId = TenantContext.getTenantId();
        String tabStatus = (status != null && !status.trim().isEmpty()) ? status.trim().toUpperCase() : "ALL";
        boolean isAllTab = "ALL".equals(tabStatus);
        boolean isPaidTab = "PAID".equals(tabStatus);

        // Parse date range if provided
        LocalDateTime startDate = fromDate != null && !fromDate.isEmpty()
                ? LocalDate.parse(fromDate).atStartOfDay() : null;
        LocalDateTime endDate = toDate != null && !toDate.isEmpty()
                ? LocalDate.parse(toDate).atTime(23, 59, 59) : null;

        List<Map<String, Object>> resultList = new ArrayList<>();
        Set<Long> processedAdmissionIds = new HashSet<>();

        if (isPaidTab) {
            // ── PAID TAB: Discharged IPD + Paid OPD bills ──────────────────
            List<Billing> paidBills;
            if (startDate != null && endDate != null) {
                paidBills = billingRepository.findPaidBillsByDateRange(tenantId, startDate, endDate);
            } else {
                paidBills = billingRepository.findAllByTenantIdAndPaymentStatusInOrderByPaidAtDesc(
                        tenantId, List.of(PaymentStatus.PAID));
            }
            List<Billing> paidOpdBills = new ArrayList<>();

            for (Billing b : paidBills) {
                if (b.getIpdAdmission() != null) {
                    IpdAdmission adm = b.getIpdAdmission();
                    if (!processedAdmissionIds.contains(adm.getId())) {
                        processedAdmissionIds.add(adm.getId());
                        resultList.add(buildAdmissionRow(adm, b, tenantId, true));
                    }
                } else if (b.getPatient() != null) {
                    paidOpdBills.add(b);
                }
            }

            Map<Long, List<Billing>> billsByPatient = paidOpdBills.stream()
                    .filter(b -> b.getPatient() != null)
                    .collect(Collectors.groupingBy(b -> b.getPatient().getId()));
            for (Map.Entry<Long, List<Billing>> entry : billsByPatient.entrySet()) {
                resultList.add(buildOpdRow(entry.getValue(), true));
            }

        } else if (isAllTab) {
            // ── ALL TAB: Active IPD + Discharged IPD (all) + OPD (all) ──────
            // 1. Active IPD
            List<IpdAdmission> active;
            if (startDate != null && endDate != null) {
                active = admissionRepository.findAdmittedByTenantIdAndDateRange(tenantId, startDate, endDate);
            } else {
                active = admissionRepository.findByStatusAndTenantId(AdmissionStatus.ADMITTED, tenantId);
            }
            for (IpdAdmission adm : active) {
                processedAdmissionIds.add(adm.getId());
                resultList.add(buildAdmissionRow(adm, null, tenantId, false));
            }

            // 2. Discharged IPD (both paid and unpaid)
            List<Billing> allDischargedBills;
            if (startDate != null && endDate != null) {
                allDischargedBills = billingRepository.findUnpaidDischargedBillsByDateRange(tenantId, 
                        List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL, PaymentStatus.PAID), startDate, endDate);
            } else {
                allDischargedBills = billingRepository.findUnpaidDischargedBills(tenantId, 
                        List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL, PaymentStatus.PAID));
            }
            for (Billing b : allDischargedBills) {
                IpdAdmission adm = b.getIpdAdmission();
                if (adm != null && !processedAdmissionIds.contains(adm.getId())) {
                    processedAdmissionIds.add(adm.getId());
                    boolean paid = b.getPaymentStatus() == PaymentStatus.PAID;
                    resultList.add(buildAdmissionRow(adm, b, tenantId, paid));
                }
            }

            // 3. All OPD bills (never exclude patient OPD bills when admitted)
            List<Billing> allOpdBills;
            if (startDate != null && endDate != null) {
                allOpdBills = billingRepository.findOpdBillsByStatusAndDateRange(tenantId, 
                        List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL, PaymentStatus.PAID), startDate, endDate);
            } else {
                allOpdBills = billingRepository.findPendingOpdBills(tenantId, 
                        List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL, PaymentStatus.PAID));
            }
            Map<Long, List<Billing>> billsByPatient = allOpdBills.stream()
                    .filter(b -> b.getPatient() != null)
                    .collect(Collectors.groupingBy(b -> b.getPatient().getId()));
            for (Map.Entry<Long, List<Billing>> entry : billsByPatient.entrySet()) {
                resultList.add(buildOpdRow(entry.getValue(), false));
            }

        } else {
            // ── PENDING TAB: Active admitted IPD + Discharged Unpaid IPD + Pending OPD bills ────────
            
            // 1. Active IPD admissions (status = ADMITTED)
            List<IpdAdmission> active;
            if (startDate != null && endDate != null) {
                active = admissionRepository.findAdmittedByTenantIdAndDateRange(tenantId, startDate, endDate);
            } else {
                active = admissionRepository.findByStatusAndTenantId(AdmissionStatus.ADMITTED, tenantId);
            }

            for (IpdAdmission adm : active) {
                processedAdmissionIds.add(adm.getId());
                resultList.add(buildAdmissionRow(adm, null, tenantId, false));
            }

            List<PaymentStatus> pendingStatuses = List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL);

            // 2. Discharged IPD admissions whose bill is still PENDING or PARTIAL
            List<Billing> unpaidDischargedBills;
            if (startDate != null && endDate != null) {
                unpaidDischargedBills = billingRepository.findUnpaidDischargedBillsByDateRange(tenantId, pendingStatuses, startDate, endDate);
            } else {
                unpaidDischargedBills = billingRepository.findUnpaidDischargedBills(tenantId, pendingStatuses);
            }
            for (Billing b : unpaidDischargedBills) {
                IpdAdmission adm = b.getIpdAdmission();
                if (adm != null && !processedAdmissionIds.contains(adm.getId())) {
                    processedAdmissionIds.add(adm.getId());
                    resultList.add(buildAdmissionRow(adm, b, tenantId, false));
                }
            }

            // 3. Pending OPD bills (never exclude patient OPD bills when admitted)
            List<Billing> opdBills;
            if (startDate != null && endDate != null) {
                opdBills = billingRepository.findOpdBillsByStatusAndDateRange(tenantId, pendingStatuses, startDate, endDate);
            } else {
                opdBills = billingRepository.findPendingOpdBills(tenantId, pendingStatuses);
            }

            Map<Long, List<Billing>> billsByPatient = opdBills.stream()
                    .filter(b -> b.getPatient() != null)
                    .collect(Collectors.groupingBy(b -> b.getPatient().getId()));
            for (Map.Entry<Long, List<Billing>> entry : billsByPatient.entrySet()) {
                resultList.add(buildOpdRow(entry.getValue(), false));
            }
        }

        return consolidateByPatient(resultList, isPaidTab, isAllTab);
    }

    private List<Map<String, Object>> consolidateByPatient(List<Map<String, Object>> rawList, boolean isPaidTab, boolean isAllTab) {
        Map<Long, Map<String, Object>> patientMap = new LinkedHashMap<>();

        for (Map<String, Object> row : rawList) {
            Long patientId = (Long) row.get("patientId");
            if (patientId == null) continue;

            boolean isIpd = !"OPD".equals(row.get("admissionNumber"));

            if (!patientMap.containsKey(patientId)) {
                Map<String, Object> consolidated = new LinkedHashMap<>(row);
                consolidated.put("hasIpd", isIpd);
                consolidated.put("hasOpd", !isIpd);

                BigDecimal total = (BigDecimal) row.get("runningBillTotal");
                BigDecimal paid = (BigDecimal) row.get("paidAmount");
                BigDecimal bal = (BigDecimal) row.get("balanceAmount");

                if (isIpd) {
                    consolidated.put("ipdTotal", total != null ? total : BigDecimal.ZERO);
                    consolidated.put("ipdPaid", paid != null ? paid : BigDecimal.ZERO);
                    consolidated.put("ipdBalance", bal != null ? bal : BigDecimal.ZERO);
                    consolidated.put("opdTotal", BigDecimal.ZERO);
                    consolidated.put("opdPaid", BigDecimal.ZERO);
                    consolidated.put("opdBalance", BigDecimal.ZERO);
                } else {
                    consolidated.put("opdTotal", total != null ? total : BigDecimal.ZERO);
                    consolidated.put("opdPaid", paid != null ? paid : BigDecimal.ZERO);
                    consolidated.put("opdBalance", bal != null ? bal : BigDecimal.ZERO);
                    consolidated.put("ipdTotal", BigDecimal.ZERO);
                    consolidated.put("ipdPaid", BigDecimal.ZERO);
                    consolidated.put("ipdBalance", BigDecimal.ZERO);
                }
                patientMap.put(patientId, consolidated);
            } else {
                Map<String, Object> existing = patientMap.get(patientId);

                BigDecimal curTotal = (BigDecimal) existing.get("runningBillTotal");
                BigDecimal addTotal = (BigDecimal) row.get("runningBillTotal");
                BigDecimal newTotal = (curTotal != null ? curTotal : BigDecimal.ZERO)
                        .add(addTotal != null ? addTotal : BigDecimal.ZERO);

                BigDecimal curPaid = (BigDecimal) existing.get("paidAmount");
                BigDecimal addPaid = (BigDecimal) row.get("paidAmount");
                BigDecimal newPaid = (curPaid != null ? curPaid : BigDecimal.ZERO)
                        .add(addPaid != null ? addPaid : BigDecimal.ZERO);

                BigDecimal newBal = newTotal.subtract(newPaid).max(BigDecimal.ZERO);

                existing.put("runningBillTotal", newTotal);
                existing.put("paidAmount", newPaid);
                existing.put("balanceAmount", newBal);

                if (isIpd) {
                    existing.put("hasIpd", true);
                    BigDecimal curIpdTotal = (BigDecimal) existing.getOrDefault("ipdTotal", BigDecimal.ZERO);
                    BigDecimal curIpdPaid = (BigDecimal) existing.getOrDefault("ipdPaid", BigDecimal.ZERO);
                    BigDecimal curIpdBal = (BigDecimal) existing.getOrDefault("ipdBalance", BigDecimal.ZERO);
                    existing.put("ipdTotal", (curIpdTotal != null ? curIpdTotal : BigDecimal.ZERO).add(addTotal != null ? addTotal : BigDecimal.ZERO));
                    existing.put("ipdPaid", (curIpdPaid != null ? curIpdPaid : BigDecimal.ZERO).add(addPaid != null ? addPaid : BigDecimal.ZERO));
                    BigDecimal addBal = (BigDecimal) row.get("balanceAmount");
                    existing.put("ipdBalance", (curIpdBal != null ? curIpdBal : BigDecimal.ZERO).add(addBal != null ? addBal : BigDecimal.ZERO));

                    if (row.get("admissionNumber") != null && !"OPD".equals(row.get("admissionNumber"))) {
                        existing.put("admissionNumber", row.get("admissionNumber"));
                    }
                    if (row.get("bedNumber") != null && !"OPD".equals(row.get("bedNumber"))) {
                        existing.put("bedNumber", row.get("bedNumber"));
                    }
                    if (row.get("wardName") != null && !"Outpatient".equals(row.get("wardName"))) {
                        existing.put("wardName", row.get("wardName"));
                    }
                    if (row.get("primaryDoctorName") != null && !"OPD Consultant".equals(row.get("primaryDoctorName"))) {
                        existing.put("primaryDoctorName", row.get("primaryDoctorName"));
                    }
                    if (row.get("invoiceId") != null && addBal != null && addBal.compareTo(BigDecimal.ZERO) > 0) {
                        existing.put("invoiceId", row.get("invoiceId"));
                    }
                } else {
                    existing.put("hasOpd", true);
                    BigDecimal curOpdTotal = (BigDecimal) existing.getOrDefault("opdTotal", BigDecimal.ZERO);
                    BigDecimal curOpdPaid = (BigDecimal) existing.getOrDefault("opdPaid", BigDecimal.ZERO);
                    BigDecimal curOpdBal = (BigDecimal) existing.getOrDefault("opdBalance", BigDecimal.ZERO);
                    existing.put("opdTotal", (curOpdTotal != null ? curOpdTotal : BigDecimal.ZERO).add(addTotal != null ? addTotal : BigDecimal.ZERO));
                    existing.put("opdPaid", (curOpdPaid != null ? curOpdPaid : BigDecimal.ZERO).add(addPaid != null ? addPaid : BigDecimal.ZERO));
                    BigDecimal addBal = (BigDecimal) row.get("balanceAmount");
                    existing.put("opdBalance", (curOpdBal != null ? curOpdBal : BigDecimal.ZERO).add(addBal != null ? addBal : BigDecimal.ZERO));

                    if (existing.get("invoiceId") == null && row.get("invoiceId") != null) {
                        existing.put("invoiceId", row.get("invoiceId"));
                    }
                }

                // Update payment status
                if (newPaid.compareTo(BigDecimal.ZERO) > 0 && newPaid.compareTo(newTotal) >= 0 && newTotal.compareTo(BigDecimal.ZERO) > 0) {
                    existing.put("paymentStatus", "PAID");
                } else if (newPaid.compareTo(BigDecimal.ZERO) > 0 && newPaid.compareTo(newTotal) < 0) {
                    existing.put("paymentStatus", "PARTIAL");
                } else {
                    existing.put("paymentStatus", "PENDING");
                }
            }
        }

        List<Map<String, Object>> consolidatedList = new ArrayList<>();
        for (Map<String, Object> patientRow : patientMap.values()) {
            BigDecimal bal = (BigDecimal) patientRow.get("balanceAmount");
            BigDecimal total = (BigDecimal) patientRow.get("runningBillTotal");

            if (isPaidTab) {
                if (bal != null && bal.compareTo(BigDecimal.ZERO) <= 0 && total != null && total.compareTo(BigDecimal.ZERO) > 0) {
                    consolidatedList.add(patientRow);
                }
            } else if (!isAllTab) { // PENDING
                if (bal != null && bal.compareTo(BigDecimal.ZERO) > 0) {
                    consolidatedList.add(patientRow);
                }
            } else {
                consolidatedList.add(patientRow);
            }
        }

        return consolidatedList;
    }

    private Map<String, Object> buildAdmissionRow(IpdAdmission adm, Billing bill, Long tenantId, boolean isPaid) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", adm.getId());
        row.put("patientId", adm.getPatient().getId());
        row.put("admissionNumber", adm.getAdmissionNumber());
        row.put("patientName", adm.getPatient().getFirstName() + " " + adm.getPatient().getLastName());
        row.put("patientCode", adm.getPatient().getPatientCode());
        row.put("primaryDoctorName", adm.getPrimaryDoctor().getUser().getFullName());
        row.put("admissionType", adm.getAdmissionType() != null ? adm.getAdmissionType().name() : "IPD");
        row.put("admissionTime", adm.getAdmissionTime() != null ? adm.getAdmissionTime().toString() : null);
        row.put("expectedDischargeTime", adm.getExpectedDischargeTime() != null ? adm.getExpectedDischargeTime().toString() : null);
        row.put("actualDischargeTime", adm.getActualDischargeTime() != null ? adm.getActualDischargeTime().toString() : null);

        long daysAdmitted = adm.getAdmissionTime() != null
                ? ChronoUnit.DAYS.between(adm.getAdmissionTime().toLocalDate(),
                  isPaid && adm.getActualDischargeTime() != null
                      ? adm.getActualDischargeTime().toLocalDate()
                      : LocalDateTime.now().toLocalDate()) + 1
                : 0;
        row.put("daysAdmitted", daysAdmitted);

        // Current bed info (for active) or last bed (for discharged)
        BedAllocation alloc = allocationRepository
                .findByAdmissionIdAndIsCurrentTrueAndTenantId(adm.getId(), tenantId).orElse(null);
        if (alloc != null) {
            Bed bed = alloc.getBed();
            row.put("bedId", bed.getId());
            row.put("bedNumber", bed.getBedNumber());
            row.put("wardName", bed.getRoom().getWard().getName());
            row.put("roomNumber", bed.getRoom().getRoomNumber());
            row.put("roomType", bed.getRoom().getRoomType().name());
            row.put("dailyPrice", alloc.getDailyPriceAtTime());
        }

        Billing finalBill = bill != null ? bill : billingRepository.findByIpdAdmissionIdAndTenantId(adm.getId(), tenantId).orElse(null);
        BigDecimal netAmount = finalBill != null && finalBill.getNetAmount() != null ? finalBill.getNetAmount() : BigDecimal.ZERO;
        BigDecimal paidAmount = finalBill != null && finalBill.getPaidAmount() != null ? finalBill.getPaidAmount() : BigDecimal.ZERO;
        BigDecimal balanceAmount = netAmount.subtract(paidAmount).max(BigDecimal.ZERO);

        row.put("invoiceId", finalBill != null ? finalBill.getId() : null);
        row.put("invoiceNumber", finalBill != null ? finalBill.getInvoiceNumber() : null);
        row.put("runningBillTotal", netAmount);
        row.put("paidAmount", paidAmount);
        row.put("balanceAmount", balanceAmount);

        row.put("discountApproved", true);
        row.put("paymentStatus", finalBill != null ? finalBill.getPaymentStatus().name() : "PENDING");
        return row;
    }

    private Map<String, Object> buildOpdRow(List<Billing> bills, boolean isPaid) {
        Patient p = bills.get(0).getPatient();

        BigDecimal totalNet = bills.stream()
                .map(b -> b.getNetAmount() != null ? b.getNetAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalPaid = bills.stream()
                .map(b -> b.getPaidAmount() != null ? b.getPaidAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalBalance = totalNet.subtract(totalPaid).max(BigDecimal.ZERO);

        // Settlement date: latest paidAt among paid bills
        LocalDateTime settledAt = bills.stream()
                .map(Billing::getPaidAt)
                .filter(Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .orElse(null);

        String docName = "OPD Consultant";
        for (Billing b : bills) {
            if (b.getAppointment() != null && b.getAppointment().getDoctor() != null) {
                docName = b.getAppointment().getDoctor().getUser().getFullName();
                break;
            }
        }

        String invNos = bills.stream()
                .map(Billing::getInvoiceNumber)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(", "));

        Long primaryInvoiceId = bills.isEmpty() ? null : bills.get(0).getId();

        String paymentStatus;
        if (totalPaid.compareTo(BigDecimal.ZERO) > 0 && totalPaid.compareTo(totalNet) >= 0 && totalNet.compareTo(BigDecimal.ZERO) > 0) {
            paymentStatus = "PAID";
        } else if (totalPaid.compareTo(BigDecimal.ZERO) > 0 && totalPaid.compareTo(totalNet) < 0) {
            paymentStatus = "PARTIAL";
        } else {
            paymentStatus = isPaid ? "PAID" : "PENDING";
        }

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", null);
        row.put("invoiceId", primaryInvoiceId);
        row.put("patientId", p.getId());
        row.put("admissionNumber", "OPD");
        row.put("invoiceNumber", invNos);
        row.put("patientName", p.getFirstName() + " " + p.getLastName());
        row.put("patientCode", p.getPatientCode());
        row.put("primaryDoctorName", docName);
        row.put("admissionType", "OPD");
        row.put("bedNumber", "OPD");
        row.put("wardName", "Outpatient");
        row.put("roomType", "");
        row.put("daysAdmitted", 0);
        row.put("runningBillTotal", totalNet);
        row.put("paidAmount", totalPaid);
        row.put("balanceAmount", totalBalance);
        row.put("paymentStatus", paymentStatus);
        row.put("actualDischargeTime", settledAt != null ? settledAt.toString() : null);
        return row;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getAdmissionBilling(Long admissionId) {
        IpdAdmission admission = admissionRepository.findById(admissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Admission", "id", admissionId));

        Billing billing = billingRepository.findByIpdAdmissionId(admissionId).orElse(null);
        if (billing == null) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("admissionId", admissionId);
            empty.put("message", "No running bill found for this admission.");
            return empty;
        }

        List<Map<String, Object>> items = billing.getItems().stream().map(item -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", item.getId());
            m.put("description", item.getDescription());
            m.put("amount", item.getAmount());
            m.put("quantity", item.getQuantity());
            m.put("itemType", item.getItemType() != null ? item.getItemType().name() : null);
            return m;
        }).collect(Collectors.toList());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("billingId", billing.getId());
        result.put("invoiceNumber", billing.getInvoiceNumber());
        result.put("admissionId", admissionId);
        result.put("patientName", admission.getPatient().getFirstName() + " " + admission.getPatient().getLastName());
        result.put("totalAmount", billing.getTotalAmount());
        result.put("discount", billing.getDiscount());
        result.put("tax", billing.getTax());
        result.put("netAmount", billing.getNetAmount());
        result.put("paidAmount", billing.getPaidAmount());
        result.put("balance", billing.getNetAmount().subtract(billing.getPaidAmount()));
        result.put("paymentStatus", billing.getPaymentStatus().name());
        result.put("items", items);
        return result;
    }

    @Transactional
    public void transferBed(Long admissionId, Long newBedId, String transferReason) {
        Long tenantId = TenantContext.getTenantId();

        // 1. Get admission
        IpdAdmission admission = admissionRepository.findByIdAndTenantId(admissionId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Admission", "id", admissionId));

        if (admission.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new IllegalStateException("Cannot transfer bed for a discharged admission");
        }

        // 2. Get active allocation
        BedAllocation activeAlloc = allocationRepository.findByAdmissionIdAndIsCurrentTrueAndTenantId(admissionId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Active Bed Allocation", "admissionId", admissionId));

        // If shifting to the same bed, do nothing
        if (activeAlloc.getBed().getId().equals(newBedId)) {
            return;
        }

        // 3. Lock and validate new bed within the tenant
        Bed newBed = bedRepository.findByIdAndTenantIdForUpdate(newBedId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", newBedId));

        if (newBed.getStatus() != BedStatus.AVAILABLE && newBed.getStatus() != BedStatus.CLEANING) {
            throw new InvalidStateTransitionException("Bed Allocation", newBed.getStatus().name(), "OCCUPIED");
        }

        // 4. Close active allocation
        activeAlloc.setIsCurrent(false);
        activeAlloc.setEndTime(LocalDateTime.now());
        activeAlloc.setTransferReason(transferReason != null && !transferReason.trim().isEmpty() ? transferReason.trim() : "Transferred to Bed " + newBed.getBedNumber());
        allocationRepository.save(activeAlloc);

        // Free old bed - mark CLEANING so housekeeping is alerted
        Bed oldBed = activeAlloc.getBed();
        oldBed.setStatus(BedStatus.CLEANING);
        bedRepository.save(oldBed);

        // 5. Occupy new bed
        newBed.setStatus(BedStatus.OCCUPIED);
        bedRepository.save(newBed);

        // 6. Create new allocation (preserve nursing & diet rate snapshots)
        BigDecimal newDailyPrice = catalogResolver.resolveBedCharge(newBed.getRoom().getRoomType(), tenantId).getPrice();
        BedAllocation newAlloc = BedAllocation.builder()
                .admission(admission)
                .bed(newBed)
                .startTime(LocalDateTime.now())
                .isCurrent(true)
                .dailyPriceAtTime(newDailyPrice)
                .nursingChargeAtTime(activeAlloc.getNursingChargeAtTime() != null
                        ? activeAlloc.getNursingChargeAtTime()
                        : catalogResolver.resolveOptional("NURSING_CHARGE", tenantId).map(HospitalService::getPrice).orElse(null))
                .dietChargeAtTime(activeAlloc.getDietChargeAtTime() != null
                        ? activeAlloc.getDietChargeAtTime()
                        : catalogResolver.resolveOptional("DIET_CHARGE", tenantId).map(HospitalService::getPrice).orElse(null))
                .build();
        newAlloc.setTenantId(tenantId);
        allocationRepository.save(newAlloc);

        // 7. Post explicit Bed Transfer record & Higher-Category-Rule differential on Running Bill
        //    FIX: Compare against the TOTAL bed charge already billed for today (not just previous bed),
        //    so Private (₹2000) -> General (₹500) -> Private (₹2000) on the same day NEVER double-charges!
        Billing runningBill = billingRepository.findByIpdAdmissionId(admissionId).orElse(null);
        BigDecimal differential = BigDecimal.ZERO;
        Long postedItemId = null;
        String transferType;
        boolean isIcuMove = newBed.getRoom().getRoomType() == BedType.ICU || newBed.getRoom().getRoomType() == BedType.NICU;
        BigDecimal oldDailyPrice = activeAlloc.getDailyPriceAtTime() != null ? activeAlloc.getDailyPriceAtTime() : BigDecimal.ZERO;

        if (isIcuMove) {
            transferType = "ICU";
        } else if (newDailyPrice != null && newDailyPrice.compareTo(oldDailyPrice) > 0) {
            transferType = "UPGRADE";
        } else if (newDailyPrice != null && newDailyPrice.compareTo(oldDailyPrice) < 0) {
            transferType = "DOWNGRADE";
        } else {
            transferType = "LATERAL";
        }

        if (runningBill != null && runningBill.getPaymentStatus() != PaymentStatus.PAID) {
            LocalDate today = LocalDate.now();
            String dateMarker = today.toString();

            // Sum non-reversed bed/ICU charges already posted today (handles multi-hop transfers cleanly)
            BigDecimal billedToday = runningBill.getItems().stream()
                    .filter(i -> !Boolean.TRUE.equals(i.getReversed()))
                    .filter(i -> i.getItemType() == BillingItemType.BED_CHARGE || i.getItemType() == BillingItemType.ICU_CHARGE)
                    .filter(i -> (i.getCreatedAt() != null && i.getCreatedAt().toLocalDate().equals(today))
                            || (i.getDescription() != null && i.getDescription().contains(dateMarker)))
                    .map(i -> i.getAmount() != null ? i.getAmount().multiply(BigDecimal.valueOf(i.getQuantity() != null ? i.getQuantity() : 1)) : BigDecimal.ZERO)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal effectiveTodayBaseline = billedToday.max(oldDailyPrice);
            String itemDesc;
            if (newDailyPrice != null && newDailyPrice.compareTo(effectiveTodayBaseline) > 0) {
                differential = newDailyPrice.subtract(effectiveTodayBaseline);
                itemDesc = "Bed Upgrade: " + oldBed.getBedNumber() + " → " + newBed.getBedNumber()
                        + " (" + newBed.getRoom().getRoomType() + ") [Rate diff: ₹" + differential + " - " + dateMarker + "]";
            } else if (newDailyPrice != null && newDailyPrice.compareTo(oldDailyPrice) < 0) {
                itemDesc = "Bed Step-Down: " + oldBed.getBedNumber() + " → " + newBed.getBedNumber()
                        + " (" + newBed.getRoom().getRoomType() + ") [Effective next cycle: ₹" + newDailyPrice + "/d - " + dateMarker + "]";
            } else {
                itemDesc = "Bed Transfer: " + oldBed.getBedNumber() + " → " + newBed.getBedNumber()
                        + " (" + newBed.getRoom().getRoomType() + ") - " + dateMarker;
            }

            BillingItem transferItem = BillingItem.builder()
                    .billing(runningBill)
                    .description(itemDesc)
                    .amount(differential)
                    .quantity(1)
                    .itemType(isIcuMove ? BillingItemType.ICU_CHARGE : BillingItemType.BED_CHARGE)
                    .sourceModule("TRANSFER")
                    .sourceRefId(String.valueOf(newAlloc.getId()))
                    .createdByName(currentActor())
                    .build();
            runningBill.getItems().add(transferItem);

            BigDecimal newTotal = runningBill.getTotalAmount().add(differential);
            runningBill.setTotalAmount(newTotal);

            BigDecimal discount = runningBill.getDiscount() != null ? runningBill.getDiscount() : BigDecimal.ZERO;
            BigDecimal tax = runningBill.getTax() != null ? runningBill.getTax() : BigDecimal.ZERO;
            runningBill.setNetAmount(newTotal.subtract(discount).add(tax));
            runningBill = billingRepository.save(runningBill);
            postedItemId = transferItem.getId();
            log.info("Posted bed transfer line item '{}' (₹{}) for admission {}", itemDesc, differential, admission.getAdmissionNumber());
        }

        // 8. Immutable BedTransferLog + Audit Log
        BedTransferLog tLog = BedTransferLog.builder()
                .admission(admission)
                .fromBed(oldBed)
                .toBed(newBed)
                .transferType(transferType)
                .status("CONFIRMED")
                .fromDailyRate(oldDailyPrice)
                .toDailyRate(newDailyPrice)
                .differentialPosted(differential)
                .billingItemId(postedItemId)
                .previousBedReserved(false)
                .reason(transferReason)
                .initiatedBy(currentActor())
                .build();
        tLog.setTenantId(tenantId);
        transferLogRepository.save(tLog);

        IpdBillingAuditLog trAudit = IpdBillingAuditLog.builder()
                .admissionId(admission.getId())
                .billingId(runningBill != null ? runningBill.getId() : null)
                .action("BED_TRANSFER_" + transferType)
                .entityType("TRANSFER")
                .entityId(tLog.getId())
                .amount(differential)
                .details("Shifted Bed " + oldBed.getBedNumber() + " → " + newBed.getBedNumber()
                        + " (" + transferType + ", diff ₹" + differential + ")"
                        + (transferReason != null && !transferReason.isBlank() ? " · " + transferReason : ""))
                .actor(currentActor())
                .build();
        trAudit.setTenantId(tenantId);
        auditLogRepository.save(trAudit);

        log.info("Transferred patient in Admission {} from Bed {} to Bed {} (Reason: {})", admissionId, oldBed.getBedNumber(), newBed.getBedNumber(), transferReason);
    }

    private AdmissionResponse mapToResponse(IpdAdmission admission, Bed currentBed) {
        AdmissionResponse.AdmissionResponseBuilder b = AdmissionResponse.builder()
                .id(admission.getId())
                .admissionNumber(admission.getAdmissionNumber())
                .patientId(admission.getPatient().getId())
                .patientName(admission.getPatient().getFirstName() + " " + admission.getPatient().getLastName())
                .patientCode(admission.getPatient().getPatientCode())
                .primaryDoctorId(admission.getPrimaryDoctor().getId())
                .primaryDoctorName(admission.getPrimaryDoctor().getUser().getFullName())
                .opdAppointmentId(admission.getOpdAppointment() != null ? admission.getOpdAppointment().getId() : null)
                .admissionType(admission.getAdmissionType())
                .status(admission.getStatus())
                .admissionTime(admission.getAdmissionTime())
                .expectedDischargeTime(admission.getExpectedDischargeTime())
                .depositAmount(admission.getDepositAmount())
                .preAuthId(admission.getPreAuthId());

        if (currentBed != null) {
            b.currentBedId(currentBed.getId())
             .currentBedNumber(currentBed.getBedNumber())
             .currentRoomNumber(currentBed.getRoom().getRoomNumber())
             .currentRoomType(currentBed.getRoom().getRoomType() != null ? currentBed.getRoom().getRoomType().name() : null)
             .currentWardName(currentBed.getRoom().getWard().getName());
        }

        return b.build();
    }
}
