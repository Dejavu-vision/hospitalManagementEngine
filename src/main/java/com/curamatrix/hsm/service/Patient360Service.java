package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.*;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Period;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Unified Patient 360° aggregation service.
 * Consolidates real database records across Patient, Appointments, Consultations/Diagnoses,
 * Prescriptions, Laboratory (in-house & outsourced), Radiology/Diagnostics, Pharmacy billing,
 * IPD Admissions, Bed Allocations/Transfers, Billing Accounts, and Payments.
 * Strictly tenant-isolated and role-aware; never duplicates records or merges unrelated invoices.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class Patient360Service {

    private final PatientRepository patientRepository;
    private final AppointmentRepository appointmentRepository;
    private final DiagnosisRepository diagnosisRepository;
    private final LabPrescriptionRepository labPrescriptionRepository;
    private final DiagnosticOrderRepository diagnosticOrderRepository;
    private final IpdAdmissionRepository admissionRepository;
    private final BedAllocationRepository bedAllocationRepository;
    private final BillingRepository billingRepository;
    private final PaymentRepository paymentRepository;
    private final LabReportVersionRepository reportVersionRepository;

    @Transactional(readOnly = true)
    public Map<String, Object> getPatient360(Long patientId, Long appointmentIdFilter, Long admissionIdFilter) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) throw new IllegalStateException("Tenant context is missing.");

        Patient patient = patientRepository.findByIdAndTenantId(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));

        Set<String> roles = currentRoles();
        boolean isAdmin = roles.contains("ROLE_ADMIN") || roles.contains("ROLE_SUPER_ADMIN");
        boolean isReception = roles.contains("ROLE_RECEPTIONIST");
        boolean isDoctor = roles.contains("ROLE_DOCTOR");
        boolean isNurse = roles.contains("ROLE_NURSE");
        boolean isLab = roles.contains("ROLE_LAB_STAFF");
        boolean isPharmacist = roles.contains("ROLE_PHARMACIST");

        boolean canSeeFinancial = isAdmin || isReception || isPharmacist;
        boolean canSeeClinical = isAdmin || isDoctor || isNurse || isReception || isPharmacist || isLab;

        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();

        // ── Load real tenant-scoped records ──────────────────────────────────
        List<Appointment> appointments = new ArrayList<>(appointmentRepository.findAllByPatientIdAndTenantId(patientId, tenantId));
        appointments.sort(Comparator
                .comparing(Appointment::getAppointmentDate, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(a -> a.getAppointmentTime() != null ? a.getAppointmentTime() : LocalTime.MIN)
                .reversed());

        List<Diagnosis> diagnoses = diagnosisRepository.findByPatientIdAndTenantId(patientId, tenantId);
        Map<Long, Diagnosis> diagByAppt = new HashMap<>();
        for (Diagnosis d : diagnoses) {
            if (d.getAppointment() != null) diagByAppt.put(d.getAppointment().getId(), d);
        }

        List<LabPrescription> labRxList = labPrescriptionRepository.findByPatientIdAndTenantIdOrderByCreatedAtDesc(patientId, tenantId);
        List<LabTest> allLabTests = new ArrayList<>();
        for (LabPrescription rx : labRxList) {
            if (rx.getLabTests() != null) allLabTests.addAll(rx.getLabTests());
        }

        List<DiagnosticOrder> diagOrders = diagnosticOrderRepository.findByTenantIdAndPatientIdOrderByOrderedAtDesc(tenantId, patientId);

        List<IpdAdmission> admissions = new ArrayList<>(admissionRepository.findByPatientIdAndTenantId(patientId, tenantId));
        admissions.sort(Comparator.comparing(IpdAdmission::getAdmissionTime, Comparator.nullsFirst(Comparator.naturalOrder())).reversed());

        Map<Long, List<BedAllocation>> allocsByAdm = new HashMap<>();
        Map<Long, BedAllocation> currentBedByAdm = new HashMap<>();
        for (IpdAdmission adm : admissions) {
            List<BedAllocation> allocs = bedAllocationRepository.findByAdmissionIdAndTenantIdOrderByStartTimeDesc(adm.getId(), tenantId);
            allocsByAdm.put(adm.getId(), allocs);
            allocs.stream().filter(a -> Boolean.TRUE.equals(a.getIsCurrent())).findFirst()
                    .ifPresent(cur -> currentBedByAdm.put(adm.getId(), cur));
        }

        IpdAdmission activeAdmission = admissions.stream()
                .filter(a -> a.getStatus() == AdmissionStatus.ADMITTED)
                .findFirst().orElse(null);
        BedAllocation activeBedAlloc = activeAdmission != null ? currentBedByAdm.get(activeAdmission.getId()) : null;

        List<Billing> billings = billingRepository.findAllByPatientIdAndTenantId(patientId, tenantId).stream()
                .sorted(Comparator.comparing(Billing::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        List<Payment> allPayments = paymentRepository.findAllByPatientIdAndTenantId(patientId, tenantId).stream()
                .sorted(Comparator.comparing(Payment::getTimestamp, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        Map<Long, List<Payment>> paymentsByBillId = allPayments.stream()
                .filter(p -> p.getBilling() != null)
                .collect(Collectors.groupingBy(p -> p.getBilling().getId()));

        // Determine medicine billing presence per appointment / globally (for pending pharmacy check)
        Set<Long> apptsWithMedBilling = new HashSet<>();
        Set<Long> apptsWithPaidMedBilling = new HashSet<>();
        Map<Long, String> billingItemPayStatus = new HashMap<>();
        boolean anyMedBillingRecent = false;
        for (Billing b : billings) {
            if (b.getPaymentStatus() == PaymentStatus.CANCELLED) continue;
            if (b.getItems() != null) {
                for (BillingItem bi : b.getItems()) {
                    if (bi.getId() != null && bi.getPaymentStatus() != null) {
                        billingItemPayStatus.put(bi.getId(), bi.getPaymentStatus().name());
                    }
                }
            }
            List<BillingItem> medItems = b.getItems() == null ? List.of() : b.getItems().stream()
                    .filter(i -> i.getItemType() == BillingItemType.MEDICINE)
                    .toList();
            if (!medItems.isEmpty()) {
                if (b.getAppointment() != null) {
                    apptsWithMedBilling.add(b.getAppointment().getId());
                    boolean allMedPaid = medItems.stream().allMatch(i -> i.getPaymentStatus() == PaymentStatus.PAID);
                    if (allMedPaid) apptsWithPaidMedBilling.add(b.getAppointment().getId());
                }
                if (b.getCreatedAt() != null && b.getCreatedAt().isAfter(now.minusDays(30))) anyMedBillingRecent = true;
            }
        }

        // ── Encounter / Admission Selector options ───────────────────────────
        List<Map<String, Object>> encounterOptions = new ArrayList<>();
        for (IpdAdmission adm : admissions) {
            BedAllocation cur = currentBedByAdm.get(adm.getId());
            Map<String, Object> opt = new LinkedHashMap<>();
            opt.put("key", "IPD:" + adm.getId());
            opt.put("type", "IPD");
            opt.put("id", adm.getId());
            opt.put("label", adm.getAdmissionNumber() + " · " + adm.getStatus().name()
                    + (cur != null && cur.getBed() != null ? " (" + formatBedLabel(cur.getBed()) + ")" : ""));
            opt.put("date", adm.getAdmissionTime());
            opt.put("status", adm.getStatus().name());
            opt.put("bedId", cur != null && cur.getBed() != null ? cur.getBed().getId() : null);
            encounterOptions.add(opt);
        }
        for (Appointment appt : appointments) {
            Map<String, Object> opt = new LinkedHashMap<>();
            opt.put("key", "OPD:" + appt.getId());
            opt.put("type", "OPD");
            opt.put("id", appt.getId());
            opt.put("label", (appt.getAppointmentDate() != null ? appt.getAppointmentDate().toString() : "OPD")
                    + " · " + (appt.getDoctor() != null && appt.getDoctor().getUser() != null ? "Dr. " + appt.getDoctor().getUser().getFullName() : "Doctor")
                    + " · " + appt.getStatus().name());
            opt.put("date", appt.getAppointmentDate());
            opt.put("status", appt.getStatus().name());
            encounterOptions.add(opt);
        }

        // ── Consultations & Prescribed Medicines ─────────────────────────────
        List<Map<String, Object>> consultations = new ArrayList<>();
        List<Map<String, Object>> allPrescriptions = new ArrayList<>();
        for (Diagnosis d : diagnoses) {
            Appointment appt = d.getAppointment();
            if (appointmentIdFilter != null && (appt == null || !appointmentIdFilter.equals(appt.getId()))) continue;
            if (admissionIdFilter != null) continue; // diagnoses belong to OPD appointments

            List<Map<String, Object>> medList = new ArrayList<>();
            boolean billedMed = appt != null && apptsWithMedBilling.contains(appt.getId());
            boolean paidMed = appt != null && apptsWithPaidMedBilling.contains(appt.getId());
            if (d.getPrescriptions() != null) {
                for (Prescription rx : d.getPrescriptions()) {
                    String medName = rx.getMedicine() != null ? rx.getMedicine().getName()
                            : (rx.getCustomMedicineName() != null ? rx.getCustomMedicineName() : "Medicine");
                    String strength = rx.getMedicine() != null ? rx.getMedicine().getStrength() : rx.getCustomMedicineStrength();
                    Map<String, Object> mm = new LinkedHashMap<>();
                    mm.put("id", rx.getId());
                    mm.put("diagnosisId", d.getId());
                    mm.put("appointmentId", appt != null ? appt.getId() : null);
                    mm.put("doctorName", d.getDoctor() != null && d.getDoctor().getUser() != null ? d.getDoctor().getUser().getFullName() : null);
                    mm.put("prescribedAt", d.getCreatedAt());
                    mm.put("medicineName", medName);
                    mm.put("strength", strength);
                    mm.put("form", rx.getCustomMedicineForm());
                    mm.put("dosage", rx.getDosage());
                    mm.put("frequency", rx.getFrequency());
                    mm.put("durationDays", rx.getDurationDays());
                    mm.put("instructions", rx.getInstructions());
                    mm.put("billed", billedMed);
                    mm.put("paymentStatus", paidMed ? "PAID" : (billedMed ? "PENDING" : "UNBILLED"));
                    medList.add(mm);
                    allPrescriptions.add(mm);
                }
            }

            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("diagnosisId", d.getId());
            cm.put("appointmentId", appt != null ? appt.getId() : null);
            cm.put("appointmentDate", appt != null ? appt.getAppointmentDate() : null);
            cm.put("doctorName", d.getDoctor() != null && d.getDoctor().getUser() != null ? d.getDoctor().getUser().getFullName() : null);
            cm.put("departmentName", appt != null && appt.getDoctor() != null && appt.getDoctor().getDepartment() != null
                    ? appt.getDoctor().getDepartment().getName() : null);
            cm.put("symptoms", d.getSymptoms());
            cm.put("diagnosis", d.getDiagnosis());
            cm.put("clinicalNotes", d.getClinicalNotes());
            cm.put("investigationsText", d.getInvestigations());
            cm.put("severity", d.getSeverity() != null ? d.getSeverity().name() : null);
            cm.put("followUpDate", d.getFollowUpDate());
            cm.put("temperature", d.getTemperature());
            cm.put("bloodPressure", d.getBloodPressure());
            cm.put("weight", d.getWeight());
            cm.put("amended", Boolean.TRUE.equals(d.getAmended()));
            cm.put("amendedAt", d.getAmendedAt());
            cm.put("amendmentReason", d.getAmendmentReason());
            cm.put("createdAt", d.getCreatedAt());
            cm.put("medicines", medList);
            consultations.add(cm);
        }
        consultations.sort(Comparator.comparing(
                (Map<String, Object> m) -> (LocalDateTime) m.get("createdAt"),
                Comparator.nullsFirst(Comparator.naturalOrder())).reversed());

        // ── Lab Tests (in-house & outsourced — strictly scoped to selected encounter/admission) ──
        List<Map<String, Object>> labRows = new ArrayList<>();
        List<Map<String, Object>> historicalLabRows = new ArrayList<>();
        List<LabTest> scopedLabTests = new ArrayList<>();
        for (LabTest t : allLabTests) {
            LabPrescription rx = t.getLabPrescription();
            Long apptId = rx != null && rx.getAppointment() != null ? rx.getAppointment().getId() : null;
            Long admId = rx != null && rx.getIpdAdmission() != null ? rx.getIpdAdmission().getId() : null;
            boolean inScope = true;
            if (appointmentIdFilter != null) inScope = appointmentIdFilter.equals(apptId);
            else if (admissionIdFilter != null) inScope = admissionIdFilter.equals(admId);
            if (inScope) scopedLabTests.add(t);

            boolean overdue = t.getStatus() != TestStatus.COMPLETED && t.getStatus() != TestStatus.CANCELLED
                    && t.getExpectedReportAt() != null && now.isAfter(t.getExpectedReportAt());
            boolean awaitingVerify = t.getReportStatus() == LabReportStatus.PENDING_VERIFICATION;
            if (!awaitingVerify && t.getCurrentReportVersionId() != null) {
                awaitingVerify = reportVersionRepository.findByIdAndTenantId(t.getCurrentReportVersionId(), tenantId)
                        .map(v -> v.getVerifiedAt() == null).orElse(false);
            }

            boolean readOnly = t.getStatus() == TestStatus.COMPLETED || t.getStatus() == TestStatus.CANCELLED;
            Map<String, Object> lm = new LinkedHashMap<>();
            lm.put("id", t.getId());
            lm.put("orderCategory", "LABORATORY");
            lm.put("prescriptionId", rx != null ? rx.getId() : null);
            lm.put("appointmentId", apptId);
            lm.put("ipdAdmissionId", admId);
            lm.put("admissionNumber", rx != null && rx.getIpdAdmission() != null ? rx.getIpdAdmission().getAdmissionNumber() : null);
            lm.put("consultationId", rx != null ? rx.getConsultationId() : null);
            lm.put("doctorId", rx != null && rx.getDoctor() != null ? rx.getDoctor().getId() : null);
            lm.put("supplementary", rx != null && Boolean.TRUE.equals(rx.getSupplementary()));
            lm.put("readOnly", readOnly);
            lm.put("serviceName", t.getLabService() != null ? t.getLabService().getServiceName() : null);
            lm.put("serviceCode", t.getLabService() != null ? t.getLabService().getServiceCode() : null);
            lm.put("category", t.getLabService() != null && t.getLabService().getCategory() != null ? t.getLabService().getCategory().name() : null);
            lm.put("status", t.getStatus() != null ? t.getStatus().name() : "PENDING");
            lm.put("sampleStatus", t.getSampleStatus() != null ? t.getSampleStatus().name() : "PENDING_COLLECTION");
            lm.put("specimenBarcode", t.getSpecimenBarcode());
            lm.put("fulfillmentType", t.getFulfillmentType() != null ? t.getFulfillmentType() : "IN_HOUSE");
            lm.put("partnerLabName", t.getPartnerLabName());
            lm.put("billingResponsibility", t.getBillingResponsibility() != null ? t.getBillingResponsibility().name() : "HOSPITAL_COLLECTS");
            lm.put("billedPrice", canSeeFinancial ? t.getBilledPrice() : null);
            lm.put("refundedAmount", canSeeFinancial ? t.getRefundedAmount() : null);
            lm.put("billingContext", t.getBillingContext());
            lm.put("billingItemId", t.getBillingItemId());
            String labPayStatus;
            if (t.getBillingResponsibility() == com.curamatrix.hsm.enums.LabBillingResponsibility.DIRECT_PATIENT_PAY
                    || "EXTERNAL".equalsIgnoreCase(t.getFulfillmentType())) {
                labPayStatus = "DIRECT_PAY";
            } else if (t.getBillingItemId() != null && billingItemPayStatus.containsKey(t.getBillingItemId())) {
                labPayStatus = billingItemPayStatus.get(t.getBillingItemId());
            } else {
                labPayStatus = "PENDING";
            }
            lm.put("paymentStatus", labPayStatus);
            lm.put("reportStatus", t.getReportStatus() != null ? t.getReportStatus().name() : null);
            lm.put("awaitingVerification", awaitingVerify);
            lm.put("hasCriticalResult", Boolean.TRUE.equals(t.getHasCriticalResult()));
            lm.put("criticalAcknowledged", Boolean.TRUE.equals(t.getCriticalAcknowledged()));
            lm.put("overdue", overdue);
            lm.put("expectedReportAt", t.getExpectedReportAt());
            lm.put("testDate", t.getTestDate());
            lm.put("createdAt", t.getCreatedAt());
            lm.put("completedAt", t.getCompletedAt());
            lm.put("dispatchBatchId", t.getDispatchBatch() != null ? t.getDispatchBatch().getId() : null);
            lm.put("doctorName", rx != null && rx.getDoctor() != null && rx.getDoctor().getUser() != null
                    ? rx.getDoctor().getUser().getFullName() : null);
            lm.put("documentsCount", t.getDocuments() != null ? t.getDocuments().size() : 0);
            if (inScope) {
                labRows.add(lm);
            } else {
                lm.put("readOnly", true);
                historicalLabRows.add(lm);
            }
        }

        // ── Radiology & Other Diagnostic Orders (strictly scoped to selected encounter/admission) ──
        List<Map<String, Object>> radiologyRows = new ArrayList<>();
        List<Map<String, Object>> historicalRadiologyRows = new ArrayList<>();
        List<DiagnosticOrder> scopedDiagOrders = new ArrayList<>();
        for (DiagnosticOrder o : diagOrders) {
            Long apptId = o.getAppointment() != null ? o.getAppointment().getId() : null;
            Long admId = o.getIpdAdmission() != null ? o.getIpdAdmission().getId() : null;
            boolean inScope = true;
            if (appointmentIdFilter != null) inScope = appointmentIdFilter.equals(apptId);
            else if (admissionIdFilter != null) inScope = admissionIdFilter.equals(admId);
            if (inScope) scopedDiagOrders.add(o);

            boolean readOnly = o.getStatus() == DiagnosticOrderStatus.FINALIZED || o.getStatus() == DiagnosticOrderStatus.CANCELLED;
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("id", o.getId());
            rm.put("orderCategory", "RADIOLOGY");
            rm.put("orderNumber", o.getOrderNumber());
            rm.put("appointmentId", apptId);
            rm.put("ipdAdmissionId", admId);
            rm.put("admissionNumber", o.getIpdAdmission() != null ? o.getIpdAdmission().getAdmissionNumber() : null);
            rm.put("consultationId", o.getConsultationId());
            rm.put("doctorId", o.getDoctor() != null ? o.getDoctor().getId() : null);
            rm.put("supplementary", Boolean.TRUE.equals(o.getSupplementary()));
            rm.put("readOnly", readOnly);
            rm.put("serviceName", o.getService() != null ? o.getService().getName() : null);
            rm.put("domain", o.getDomain() != null ? o.getDomain().name() : null);
            rm.put("modality", o.getService() != null ? o.getService().getModality() : null);
            rm.put("status", o.getStatus() != null ? o.getStatus().name() : null);
            rm.put("fulfillmentType", o.getFulfillmentType() != null ? o.getFulfillmentType() : "IN_HOUSE");
            rm.put("partnerLabName", o.getPartnerLabName());
            rm.put("quotedPrice", canSeeFinancial ? o.getQuotedPrice() : null);
            rm.put("paidAmount", canSeeFinancial ? o.getPaidAmount() : null);
            rm.put("paymentStatus", o.getPaymentStatus());
            rm.put("billingId", o.getBillingId());
            rm.put("invoiceNumber", o.getInvoiceNumber());
            rm.put("orderedAt", o.getOrderedAt());
            rm.put("doctorName", o.getDoctor() != null && o.getDoctor().getUser() != null ? o.getDoctor().getUser().getFullName() : null);
            if (inScope) {
                radiologyRows.add(rm);
            } else {
                rm.put("readOnly", true);
                historicalRadiologyRows.add(rm);
            }
        }

        // ── IPD Admissions & Bed History ─────────────────────────────────────
        List<Map<String, Object>> admissionRows = new ArrayList<>();
        List<Map<String, Object>> bedHistoryRows = new ArrayList<>();
        for (IpdAdmission adm : admissions) {
            if (admissionIdFilter != null && !admissionIdFilter.equals(adm.getId())) continue;
            BedAllocation cur = currentBedByAdm.get(adm.getId());
            List<BedAllocation> allocs = allocsByAdm.getOrDefault(adm.getId(), List.of());

            Map<String, Object> am = new LinkedHashMap<>();
            am.put("id", adm.getId());
            am.put("admissionNumber", adm.getAdmissionNumber());
            am.put("admissionType", adm.getAdmissionType() != null ? adm.getAdmissionType().name() : null);
            am.put("status", adm.getStatus() != null ? adm.getStatus().name() : null);
            am.put("admissionTime", adm.getAdmissionTime());
            am.put("actualDischargeTime", adm.getActualDischargeTime());
            am.put("primaryDoctorName", adm.getPrimaryDoctor() != null && adm.getPrimaryDoctor().getUser() != null
                    ? adm.getPrimaryDoctor().getUser().getFullName() : null);
            am.put("currentBedId", cur != null && cur.getBed() != null ? cur.getBed().getId() : null);
            am.put("currentBedLabel", cur != null && cur.getBed() != null ? formatBedLabel(cur.getBed()) : null);
            am.put("depositAmount", canSeeFinancial ? adm.getDepositAmount() : null);
            am.put("dischargeCleared", adm.isDischargeCleared());
            am.put("invoiceGenerated", adm.isInvoiceGenerated());
            am.put("hasDischargeSummary", adm.getDischargeSummary() != null && !adm.getDischargeSummary().isBlank());
            am.put("dischargeSummary", adm.getDischargeSummary());
            am.put("bedTransfersCount", Math.max(0, allocs.size() - 1));
            admissionRows.add(am);

            for (BedAllocation ba : allocs) {
                Map<String, Object> bm = new LinkedHashMap<>();
                bm.put("id", ba.getId());
                bm.put("admissionId", adm.getId());
                bm.put("admissionNumber", adm.getAdmissionNumber());
                bm.put("bedId", ba.getBed() != null ? ba.getBed().getId() : null);
                bm.put("bedLabel", ba.getBed() != null ? formatBedLabel(ba.getBed()) : null);
                bm.put("startTime", ba.getStartTime());
                bm.put("endTime", ba.getEndTime());
                bm.put("current", Boolean.TRUE.equals(ba.getIsCurrent()));
                bm.put("dailyPriceAtTime", canSeeFinancial ? ba.getDailyPriceAtTime() : null);
                bm.put("transferReason", ba.getTransferReason());
                bedHistoryRows.add(bm);
            }
        }

        // ── Unified Billing Summary (strictly separate accounts!) ────────────
        BigDecimal totalCharges = BigDecimal.ZERO;
        BigDecimal totalDeposits = BigDecimal.ZERO;
        BigDecimal totalPaid = BigDecimal.ZERO;
        BigDecimal totalRefunds = BigDecimal.ZERO;
        BigDecimal totalDiscounts = BigDecimal.ZERO;
        BigDecimal totalOutstanding = BigDecimal.ZERO;
        Map<String, BigDecimal> byCategory = new LinkedHashMap<>();
        List<Map<String, Object>> billingAccounts = new ArrayList<>();

        for (Billing b : billings) {
            if (b.getPaymentStatus() == PaymentStatus.CANCELLED) continue;
            Long bApptId = b.getAppointment() != null ? b.getAppointment().getId() : null;
            Long bAdmId = b.getIpdAdmission() != null ? b.getIpdAdmission().getId() : null;
            if (appointmentIdFilter != null && !appointmentIdFilter.equals(bApptId)) continue;
            if (admissionIdFilter != null && !admissionIdFilter.equals(bAdmId)) continue;

            BigDecimal bTotal = nz(b.getTotalAmount());
            BigDecimal bDisc = nz(b.getDiscount());
            BigDecimal bTax = nz(b.getTax());
            BigDecimal bIns = nz(b.getInsuranceAdjustment());
            BigDecimal bNet = nz(b.getNetAmount());
            BigDecimal bPaid = nz(b.getPaidAmount());
            BigDecimal bBal = bNet.subtract(bPaid).max(BigDecimal.ZERO);

            totalCharges = totalCharges.add(bTotal);
            totalDiscounts = totalDiscounts.add(bDisc);
            totalPaid = totalPaid.add(bPaid);
            totalOutstanding = totalOutstanding.add(bBal);

            BigDecimal bDeposits = BigDecimal.ZERO;
            List<Map<String, Object>> itemRows = new ArrayList<>();
            for (BillingItem it : b.getItems()) {
                BigDecimal lineAmt = nz(it.getAmount()).multiply(BigDecimal.valueOf(it.getQuantity() != null ? it.getQuantity() : 1));
                if (it.getItemType() == BillingItemType.DEPOSIT) {
                    bDeposits = bDeposits.add(lineAmt);
                    totalDeposits = totalDeposits.add(lineAmt);
                } else {
                    String catKey = it.getItemType() != null ? it.getItemType().name() : "OTHER";
                    byCategory.merge(catKey, lineAmt, BigDecimal::add);
                }
                Map<String, Object> im = new LinkedHashMap<>();
                im.put("id", it.getId());
                im.put("description", it.getDescription());
                im.put("itemType", it.getItemType() != null ? it.getItemType().name() : "OTHER");
                im.put("quantity", it.getQuantity());
                im.put("amount", it.getAmount());
                im.put("discount", it.getDiscount());
                im.put("paidAmount", it.getPaidAmount());
                im.put("paymentStatus", it.getPaymentStatus() != null ? it.getPaymentStatus().name() : null);
                itemRows.add(im);
            }

            List<Map<String, Object>> payRows = new ArrayList<>();
            for (Payment pay : paymentsByBillId.getOrDefault(b.getId(), List.of())) {
                if (pay.getAmount() != null && pay.getAmount().compareTo(BigDecimal.ZERO) < 0) {
                    totalRefunds = totalRefunds.add(pay.getAmount().abs());
                }
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("id", pay.getId());
                pm.put("amount", pay.getAmount());
                pm.put("method", pay.getMethod() != null ? pay.getMethod().name() : null);
                pm.put("receiptNumber", pay.getReceiptNumber());
                pm.put("referenceNumber", pay.getReferenceNumber());
                pm.put("timestamp", pay.getTimestamp());
                payRows.add(pm);
            }

            String contextType = bAdmId != null ? "IPD" : (bApptId != null ? "OPD" : "WALK_IN");
            BedAllocation admBed = bAdmId != null ? currentBedByAdm.get(bAdmId) : null;

            Map<String, Object> acc = new LinkedHashMap<>();
            acc.put("id", b.getId());
            acc.put("invoiceNumber", b.getInvoiceNumber());
            acc.put("contextType", contextType);
            acc.put("appointmentId", bApptId);
            acc.put("admissionId", bAdmId);
            acc.put("admissionNumber", b.getIpdAdmission() != null ? b.getIpdAdmission().getAdmissionNumber() : null);
            acc.put("bedId", admBed != null && admBed.getBed() != null ? admBed.getBed().getId() : null);
            acc.put("totalAmount", bTotal);
            acc.put("discount", bDisc);
            acc.put("tax", bTax);
            acc.put("insuranceAdjustment", bIns);
            acc.put("netAmount", bNet);
            acc.put("paidAmount", bPaid);
            acc.put("deposits", bDeposits);
            acc.put("balance", bBal);
            acc.put("paymentStatus", b.getPaymentStatus() != null ? b.getPaymentStatus().name() : "PENDING");
            acc.put("createdAt", b.getCreatedAt());
            acc.put("items", itemRows);
            acc.put("payments", payRows);
            billingAccounts.add(acc);
        }
        // Include lab refunds tracked on cancelled lab tests
        for (LabTest lt : allLabTests) {
            if (lt.getRefundedAmount() != null && lt.getRefundedAmount().compareTo(BigDecimal.ZERO) > 0) {
                totalRefunds = totalRefunds.add(lt.getRefundedAmount());
            }
        }

        // Count unbilled billable services
        long unbilledLabCount = labRows.stream()
                .filter(l -> !"CANCELLED".equals(l.get("status"))
                        && !"EXTERNAL".equals(l.get("fulfillmentType"))
                        && !"DIRECT_PATIENT_PAY".equals(l.get("billingResponsibility"))
                        && l.get("billingItemId") == null)
                .count();
        long unbilledDiagCount = radiologyRows.stream()
                .filter(r -> !"CANCELLED".equals(r.get("status"))
                        && !"EXTERNAL".equals(r.get("fulfillmentType"))
                        && !"NOT_REQUIRED".equals(r.get("paymentStatus"))
                        && r.get("billingId") == null)
                .count();

        // ── Actionable Pending Tasks (ONLY from selected encounter/admission — never mixed!) ──
        List<Map<String, Object>> pendingTasks = new ArrayList<>();
        for (LabTest t : scopedLabTests) {
            if (t.getStatus() == TestStatus.CANCELLED) continue;
            String svcName = t.getLabService() != null ? t.getLabService().getServiceName() : "Lab Test";
            String patSearch = patient.getPatientCode() != null ? patient.getPatientCode() : patient.getFirstName();
            String encodedSearch = encode(t.getSpecimenBarcode() != null ? t.getSpecimenBarcode() : patSearch);

            if (t.getSampleStatus() == SampleTrackingStatus.PENDING_COLLECTION || t.getSampleStatus() == SampleTrackingStatus.RECOLLECTION_REQUIRED) {
                String targetTab = "OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType()) ? "OUTSOURCED" : "IN_HOUSE";
                pendingTasks.add(task("SAMPLE_NOT_COLLECTED", "HIGH", svcName + " — Sample not collected",
                        (t.getSampleStatus() == SampleTrackingStatus.RECOLLECTION_REQUIRED ? "Recollection required" : "Awaiting phlebotomy")
                                + (t.getPartnerLabName() != null ? " · " + t.getPartnerLabName() : ""),
                        "Collect Sample", "/lab/operations?tab=" + targetTab + "&search=" + encodedSearch, "LAB"));
            } else if ("OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType()) && t.getSampleStatus() == SampleTrackingStatus.COLLECTED && t.getDispatchBatch() == null) {
                pendingTasks.add(task("AWAITING_DISPATCH", "MEDIUM", svcName + " — Ready for external dispatch",
                        "Partner: " + (t.getPartnerLabName() != null ? t.getPartnerLabName() : "Not assigned"),
                        "Dispatch Sample", "/lab/operations?tab=DISPATCH&search=" + encodedSearch, "LAB"));
            } else if ("OUTSOURCED".equalsIgnoreCase(t.getFulfillmentType()) && t.getStatus() != TestStatus.COMPLETED) {
                boolean overdue = t.getExpectedReportAt() != null && now.isAfter(t.getExpectedReportAt());
                pendingTasks.add(task("EXTERNAL_REPORT_PENDING", overdue ? "CRITICAL" : "MEDIUM",
                        svcName + (overdue ? " — OVERDUE External Report" : " — External report pending"),
                        "Partner: " + (t.getPartnerLabName() != null ? t.getPartnerLabName() : "External Lab"),
                        "Upload Report", "/lab/operations?tab=PENDING_EXTERNAL_REPORTS&search=" + encodedSearch, "LAB"));
            }
            if (Boolean.TRUE.equals(t.getHasCriticalResult()) && !Boolean.TRUE.equals(t.getCriticalAcknowledged())) {
                pendingTasks.add(task("CRITICAL_RESULT_UNACK", "CRITICAL", svcName + " — CRITICAL result unacknowledged",
                        "Immediate clinical review required", "Review & Ack", "/lab/operations?tab=COMPLETED_REPORTS&search=" + encodedSearch, "CLINICAL"));
            } else if (t.getReportStatus() == LabReportStatus.PENDING_VERIFICATION) {
                pendingTasks.add(task("REPORT_AWAITING_VERIFY", "HIGH", svcName + " — Report awaiting verification",
                        "Verify before releasing final result", "Verify Report", "/lab/operations?tab=COMPLETED_REPORTS&search=" + encodedSearch, "LAB"));
            }
        }

        for (DiagnosticOrder o : scopedDiagOrders) {
            if (o.getStatus() == DiagnosticOrderStatus.CANCELLED || o.getStatus() == DiagnosticOrderStatus.FINALIZED) continue;
            boolean external = "EXTERNAL".equalsIgnoreCase(o.getFulfillmentType()) || "NOT_REQUIRED".equalsIgnoreCase(o.getPaymentStatus());
            String label = o.getService() != null ? o.getService().getName() : "Diagnostic Order";
            if (!external && !"PAID".equalsIgnoreCase(o.getPaymentStatus())) {
                pendingTasks.add(task("DIAG_PAYMENT_PENDING", "MEDIUM", label + " — Radiology payment pending",
                        "Order " + o.getOrderNumber(), "Collect / Open",
                        "/diagnostics?patientId=" + patientId + "&orderId=" + o.getId(), "RADIOLOGY"));
            } else {
                pendingTasks.add(task("DIAG_REPORT_PENDING", "MEDIUM", label + " — " + o.getStatus().name(),
                        "Order " + o.getOrderNumber(), "Open Order",
                        "/diagnostics?patientId=" + patientId + "&orderId=" + o.getId(), "RADIOLOGY"));
            }
        }

        long pendingPharmacyCount = 0;
        for (Map<String, Object> rx : allPrescriptions) {
            if (!Boolean.TRUE.equals(rx.get("billed")) && !anyMedBillingRecent) {
                pendingPharmacyCount++;
            }
        }
        if (pendingPharmacyCount > 0) {
            pendingTasks.add(task("PHARMACY_PENDING", "MEDIUM",
                    pendingPharmacyCount + " prescribed medicine(s) awaiting dispensing / billing",
                    "Doctor-prescribed medications from consultation",
                    "Open Pharmacy", "/dashboard/pharmacist?patientId=" + patientId, "PHARMACY"));
        }

        if (canSeeFinancial) {
            for (Map<String, Object> acc : billingAccounts) {
                BigDecimal bal = (BigDecimal) acc.get("balance");
                if (bal != null && bal.compareTo(BigDecimal.ZERO) > 0) {
                    String invNo = String.valueOf(acc.get("invoiceNumber"));
                    String route = "IPD".equals(acc.get("contextType")) && acc.get("bedId") != null
                            ? "/ipd/running-bill/" + acc.get("bedId")
                            : "/reception/billing/pay/" + acc.get("id");
                    pendingTasks.add(task("PAYMENT_PENDING", "HIGH",
                            "Pending payment ₹" + bal.toPlainString() + " (" + invNo + ")",
                            acc.get("contextType") + " account balance due",
                            "Collect Payment", route, "BILLING"));
                }
            }
            if (unbilledLabCount + unbilledDiagCount > 0) {
                pendingTasks.add(task("UNBILLED_SERVICES", "MEDIUM",
                        (unbilledLabCount + unbilledDiagCount) + " service(s) awaiting billing",
                        unbilledLabCount + " lab · " + unbilledDiagCount + " radiology/diagnostic",
                        "Open Billing", "/reception/billing?patientId=" + patientId, "BILLING"));
            }
        }

        if (activeAdmission != null) {
            Long bedId = activeBedAlloc != null && activeBedAlloc.getBed() != null ? activeBedAlloc.getBed().getId() : null;
            if (!activeAdmission.isDischargeCleared()) {
                pendingTasks.add(task("DISCHARGE_CLEARANCE_PENDING", "LOW",
                        activeAdmission.getAdmissionNumber() + " — Clinical/Dept discharge clearance pending",
                        "Patient is currently admitted", "Open IPD Bill",
                        bedId != null ? "/ipd/running-bill/" + bedId : "/ipd/beds", "IPD"));
            } else if (!activeAdmission.isInvoiceGenerated()) {
                pendingTasks.add(task("FINAL_INVOICE_PENDING", "HIGH",
                        activeAdmission.getAdmissionNumber() + " — Final discharge invoice pending",
                        "Doctor cleared discharge", "Finalize Bill",
                        bedId != null ? "/ipd/running-bill/" + bedId : "/ipd/beds", "IPD"));
            }
        }

        // ── Chronological Patient Journey Timeline ───────────────────────────
        List<Map<String, Object>> timeline = buildTimeline(patient, appointments, diagnoses, allLabTests,
                diagOrders, admissions, allocsByAdm, billings, allPayments, canSeeFinancial);

        // ── Patient Overview Header ──────────────────────────────────────────
        Appointment lastAppt = appointments.isEmpty() ? null : appointments.get(0);
        Diagnosis lastDiag = consultations.isEmpty() ? null : diagnoses.stream()
                .max(Comparator.comparing(Diagnosis::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))).orElse(null);

        String currentStatus = activeAdmission != null ? "ADMITTED"
                : (Boolean.TRUE.equals(patient.getCheckedIn()) && !Boolean.TRUE.equals(patient.getCheckedOut()) ? "CHECKED_IN" : "OUTPATIENT");

        String consultingDoctor = activeAdmission != null && activeAdmission.getPrimaryDoctor() != null && activeAdmission.getPrimaryDoctor().getUser() != null
                ? activeAdmission.getPrimaryDoctor().getUser().getFullName()
                : (lastAppt != null && lastAppt.getDoctor() != null && lastAppt.getDoctor().getUser() != null
                        ? lastAppt.getDoctor().getUser().getFullName() : null);

        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("id", patient.getId());
        overview.put("patientCode", patient.getPatientCode());
        overview.put("fullName", (patient.getFirstName() + (patient.getLastName() != null ? " " + patient.getLastName() : "")).trim());
        overview.put("age", patient.getDateOfBirth() != null ? Period.between(patient.getDateOfBirth(), today).getYears() : null);
        overview.put("gender", patient.getGender() != null ? patient.getGender().name() : null);
        overview.put("bloodGroup", patient.getBloodGroup() != null ? patient.getBloodGroup().name() : null);
        overview.put("phone", patient.getPhone());
        overview.put("email", patient.getEmail());
        overview.put("address", patient.getAddress());
        overview.put("currentStatus", currentStatus);
        overview.put("consultingDoctor", consultingDoctor);
        overview.put("lastConsultationDate", lastDiag != null ? lastDiag.getCreatedAt() : (lastAppt != null ? lastAppt.getAppointmentDate() : null));
        overview.put("lastDiagnosis", lastDiag != null ? lastDiag.getDiagnosis() : null);
        overview.put("totalVisits", appointments.size());
        overview.put("totalAdmissions", admissions.size());
        overview.put("activeAdmissionId", activeAdmission != null ? activeAdmission.getId() : null);
        overview.put("activeAdmissionNumber", activeAdmission != null ? activeAdmission.getAdmissionNumber() : null);
        overview.put("activeBedId", activeBedAlloc != null && activeBedAlloc.getBed() != null ? activeBedAlloc.getBed().getId() : null);
        overview.put("activeBedLabel", activeBedAlloc != null && activeBedAlloc.getBed() != null ? formatBedLabel(activeBedAlloc.getBed()) : null);
        overview.put("pendingInvestigations", labRows.stream().filter(l -> !"COMPLETED".equals(l.get("status")) && !"CANCELLED".equals(l.get("status"))).count()
                + radiologyRows.stream().filter(r -> !"FINALIZED".equals(r.get("status")) && !"CANCELLED".equals(r.get("status"))).count());
        overview.put("pendingPharmacyOrders", pendingPharmacyCount);
        overview.put("totalPendingTasks", pendingTasks.size());

        Map<String, Object> billingSummary = null;
        if (canSeeFinancial) {
            billingSummary = new LinkedHashMap<>();
            billingSummary.put("totalCharges", totalCharges);
            billingSummary.put("totalDeposits", totalDeposits);
            billingSummary.put("totalPaid", totalPaid);
            billingSummary.put("totalRefunds", totalRefunds);
            billingSummary.put("totalDiscounts", totalDiscounts);
            billingSummary.put("totalOutstanding", totalOutstanding);
            billingSummary.put("unbilledServicesCount", unbilledLabCount + unbilledDiagCount);
            billingSummary.put("byCategory", byCategory);
            billingSummary.put("accounts", billingAccounts);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("overview", overview);
        res.put("permissions", Map.of(
                "canSeeFinancial", canSeeFinancial,
                "canSeeClinical", canSeeClinical,
                "canManageBilling", isAdmin || isReception,
                "canManageLab", isAdmin || isLab,
                "canManagePharmacy", isAdmin || isPharmacist,
                "canManageIpd", isAdmin || isReception || isNurse || isDoctor));
        res.put("encounterOptions", encounterOptions);
        res.put("pendingTasks", pendingTasks);
        res.put("consultations", canSeeClinical ? consultations : List.of());
        res.put("prescriptions", canSeeClinical ? allPrescriptions : List.of());
        res.put("labTests", labRows);
        res.put("historicalLabTests", historicalLabRows);
        res.put("radiologyOrders", radiologyRows);
        res.put("historicalRadiologyOrders", historicalRadiologyRows);
        res.put("admissions", admissionRows);
        res.put("bedHistory", bedHistoryRows);
        res.put("billingSummary", billingSummary);
        res.put("timeline", timeline);
        return res;
    }

    private List<Map<String, Object>> buildTimeline(Patient patient, List<Appointment> appointments,
                                                    List<Diagnosis> diagnoses, List<LabTest> labTests,
                                                    List<DiagnosticOrder> diagOrders, List<IpdAdmission> admissions,
                                                    Map<Long, List<BedAllocation>> allocsByAdm, List<Billing> billings,
                                                    List<Payment> payments, boolean includeFinancial) {
        List<Map<String, Object>> events = new ArrayList<>();
        if (patient.getRegisteredAt() != null) {
            events.add(tlEvent("REGISTRATION", patient.getRegisteredAt(), "Patient Registered",
                    "UHID: " + (patient.getPatientCode() != null ? patient.getPatientCode() : patient.getId()), "DONE"));
        }
        for (Appointment a : appointments) {
            LocalDateTime ts = a.getAppointmentDate() != null
                    ? a.getAppointmentDate().atTime(a.getAppointmentTime() != null ? a.getAppointmentTime() : LocalTime.of(9, 0))
                    : a.getCreatedAt();
            events.add(tlEvent("APPOINTMENT", ts, "OPD Appointment (" + a.getStatus().name() + ")",
                    a.getDoctor() != null && a.getDoctor().getUser() != null ? "Dr. " + a.getDoctor().getUser().getFullName() : "",
                    a.getStatus().name()));
        }
        for (Diagnosis d : diagnoses) {
            events.add(tlEvent("CONSULTATION", d.getCreatedAt(), "Consultation Completed" + (Boolean.TRUE.equals(d.getAmended()) ? " (Amended)" : ""),
                    d.getDiagnosis(), "COMPLETED"));
        }
        for (LabTest lt : labTests) {
            events.add(tlEvent("LAB", lt.getCreatedAt(),
                    "Lab: " + (lt.getLabService() != null ? lt.getLabService().getServiceName() : "Test")
                            + ("OUTSOURCED".equalsIgnoreCase(lt.getFulfillmentType()) ? " [Outsourced]" : ""),
                    lt.getSampleStatus() != null ? lt.getSampleStatus().name() : lt.getStatus().name(),
                    lt.getStatus().name()));
        }
        for (DiagnosticOrder o : diagOrders) {
            events.add(tlEvent("RADIOLOGY", o.getOrderedAt(),
                    "Radiology/Dx: " + (o.getService() != null ? o.getService().getName() : o.getOrderNumber()),
                    o.getOrderNumber() + " · " + o.getStatus().name(), o.getStatus().name()));
        }
        for (IpdAdmission adm : admissions) {
            events.add(tlEvent("ADMISSION", adm.getAdmissionTime(), "IPD Admission " + adm.getAdmissionNumber(),
                    adm.getAdmissionType() != null ? adm.getAdmissionType().name() : "", adm.getStatus().name()));
            for (BedAllocation ba : allocsByAdm.getOrDefault(adm.getId(), List.of())) {
                events.add(tlEvent("BED_TRANSFER", ba.getStartTime(),
                        "Bed Allocated: " + (ba.getBed() != null ? formatBedLabel(ba.getBed()) : ""),
                        ba.getTransferReason() != null ? ba.getTransferReason() : adm.getAdmissionNumber(),
                        Boolean.TRUE.equals(ba.getIsCurrent()) ? "CURRENT" : "TRANSFERRED"));
            }
            if (adm.getActualDischargeTime() != null) {
                events.add(tlEvent("DISCHARGE", adm.getActualDischargeTime(), "Discharged — " + adm.getAdmissionNumber(),
                        adm.getDischargeSummary() != null ? "Discharge summary ready" : "", "DISCHARGED"));
            }
        }
        if (includeFinancial) {
            for (Billing b : billings) {
                events.add(tlEvent("BILLING", b.getCreatedAt(), "Invoice " + b.getInvoiceNumber(),
                        "Net ₹" + nz(b.getNetAmount()).toPlainString() + " · " + b.getPaymentStatus().name(),
                        b.getPaymentStatus().name()));
            }
            for (Payment p : payments) {
                events.add(tlEvent("PAYMENT", p.getTimestamp(),
                        "Payment ₹" + nz(p.getAmount()).toPlainString() + (p.getMethod() != null ? " (" + p.getMethod().name() + ")" : ""),
                        p.getReceiptNumber() != null ? "Receipt: " + p.getReceiptNumber() : "", "PAID"));
            }
        }
        events.sort(Comparator.comparing(
                (Map<String, Object> e) -> (LocalDateTime) e.get("timestamp"),
                Comparator.nullsLast(Comparator.reverseOrder())));
        return events;
    }

    private Map<String, Object> tlEvent(String category, LocalDateTime ts, String title, String detail, String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("category", category);
        m.put("timestamp", ts);
        m.put("title", title);
        m.put("detail", detail);
        m.put("status", status);
        return m;
    }

    private Map<String, Object> task(String code, String priority, String title, String detail,
                                     String actionLabel, String targetPath, String department) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("priority", priority);
        m.put("title", title);
        m.put("detail", detail);
        m.put("actionLabel", actionLabel);
        m.put("targetPath", targetPath);
        m.put("department", department);
        return m;
    }

    private String formatBedLabel(Bed bed) {
        String ward = (bed.getRoom() != null && bed.getRoom().getWard() != null) ? bed.getRoom().getWard().getName() : "";
        String room = bed.getRoom() != null ? bed.getRoom().getRoomNumber() : "";
        return (ward + (room.isEmpty() ? "" : " / Rm " + room) + " / Bed " + bed.getBedNumber()).trim();
    }

    private BigDecimal nz(BigDecimal v) { return v != null ? v : BigDecimal.ZERO; }

    private String encode(String s) {
        if (s == null) return "";
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    private Set<String> currentRoles() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return Set.of();
        return auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }
}
