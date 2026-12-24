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
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Unified, transaction-safe IPD Billing & Bed Management Engine.
 * Reuses existing IpdAdmission, BedAllocation, Billing, BillingItem, Payment, PreAuthRequest,
 * DiagnosticOrder, and CatalogResolverService without duplicating core modules.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IpdBillingEngineService {

    public static final List<String> CLEARANCE_DEPARTMENTS =
            List.of("PHARMACY", "LABORATORY", "RADIOLOGY", "OT", "NURSING", "BILLING");

    private static final Set<String> VALID_PAYER_TYPES =
            Set.of("CASH", "INSURANCE", "TPA", "CORPORATE", "PACKAGE");
    private static final Set<String> VALID_DISCHARGE_TYPES =
            Set.of("NORMAL", "LAMA", "DAMA", "DEATH", "EXTERNAL_TRANSFER");
    private static final Set<String> VALID_CHARGING_RULES =
            Set.of("HIGHER_CATEGORY_SAME_DAY", "MIDNIGHT_CENSUS", "PRO_RATA_HOURLY");
    private static final Set<String> VALID_CLEARANCE_STATUS =
            Set.of("PENDING", "CLEARED", "NOT_APPLICABLE");

    private final IpdAdmissionRepository admissionRepo;
    private final BedAllocationRepository allocationRepo;
    private final BedRepository bedRepo;
    private final BillingRepository billingRepo;
    private final BillingItemRepository itemRepo;
    private final PaymentRepository paymentRepo;
    private final BillingRefundRepository refundRepo;
    private final BedTransferLogRepository transferLogRepo;
    private final DischargeClearanceRepository clearanceRepo;
    private final IpdBillingPolicyRepository policyRepo;
    private final IpdPackageRepository packageRepo;
    private final IpdBillingAuditLogRepository auditRepo;
    private final DiagnosticOrderRepository diagnosticOrderRepo;
    private final PreAuthRequestRepository preAuthRepo;
    private final CatalogResolverService catalogResolver;

    private Long requireTenantId() {
        Long tid = TenantContext.getTenantId();
        if (tid == null) throw new IllegalStateException("Hospital tenant context is required.");
        return tid;
    }

    private String currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }

    private boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
    }

    private String clean(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private BigDecimal toBigDecimal(Object v, BigDecimal fallback) {
        if (v == null) return fallback;
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return fallback;
        return new BigDecimal(s);
    }

    private int toInt(Object v, int fallback) {
        if (v == null) return fallback;
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void audit(Long tenantId, Long admissionId, Long billingId, String action,
                       String entityType, Long entityId, BigDecimal amount, String details) {
        try {
            IpdBillingAuditLog entry = IpdBillingAuditLog.builder()
                    .admissionId(admissionId)
                    .billingId(billingId)
                    .action(action)
                    .entityType(entityType)
                    .entityId(entityId)
                    .amount(amount)
                    .details(details)
                    .actor(currentActor())
                    .build();
            entry.setTenantId(tenantId);
            auditRepo.save(entry);
        } catch (Exception e) {
            log.warn("Failed to write IPD billing audit log ({}): {}", action, e.getMessage());
        }
    }

    // ─── Policy Configuration (Per Hospital) ─────────────────────────────────

    @Transactional
    public Map<String, Object> getPolicy() {
        Long tid = requireTenantId();
        return mapPolicy(getOrCreatePolicy(tid));
    }

    private IpdBillingPolicy getOrCreatePolicy(Long tenantId) {
        return policyRepo.findByTenantId(tenantId).orElseGet(() -> {
            IpdBillingPolicy p = IpdBillingPolicy.builder().build();
            p.setTenantId(tenantId);
            return policyRepo.save(p);
        });
    }

    @Transactional
    public Map<String, Object> updatePolicy(Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdBillingPolicy p = getOrCreatePolicy(tid);

        String rule = clean(req.get("chargingRule"));
        if (rule != null) {
            String u = rule.toUpperCase(Locale.ROOT);
            if (!VALID_CHARGING_RULES.contains(u)) {
                throw new IllegalArgumentException("Invalid chargingRule. Allowed: " + VALID_CHARGING_RULES);
            }
            p.setChargingRule(u);
        }
        if (req.containsKey("gracePeriodHours")) {
            p.setGracePeriodHours(Math.max(0, Math.min(24, toInt(req.get("gracePeriodHours"), p.getGracePeriodHours()))));
        }
        if (req.containsKey("checkoutCutoffHour")) {
            p.setCheckoutCutoffHour(Math.max(0, Math.min(23, toInt(req.get("checkoutCutoffHour"), p.getCheckoutCutoffHour()))));
        }
        if (req.containsKey("chargeDayOneOnAdmission")) {
            p.setChargeDayOneOnAdmission(Boolean.TRUE.equals(req.get("chargeDayOneOnAdmission")));
        }
        if (req.containsKey("autoPostNursingCharge")) {
            p.setAutoPostNursingCharge(Boolean.TRUE.equals(req.get("autoPostNursingCharge")));
        }
        if (req.containsKey("autoPostDietCharge")) {
            p.setAutoPostDietCharge(Boolean.TRUE.equals(req.get("autoPostDietCharge")));
        }
        if (req.containsKey("allowTempBedReservation")) {
            p.setAllowTempBedReservation(Boolean.TRUE.equals(req.get("allowTempBedReservation")));
        }
        if (req.containsKey("discountApprovalThresholdPct")) {
            BigDecimal pct = toBigDecimal(req.get("discountApprovalThresholdPct"), p.getDiscountApprovalThresholdPct());
            p.setDiscountApprovalThresholdPct(pct.max(BigDecimal.ZERO).min(BigDecimal.valueOf(100)));
        }
        p.setUpdatedBy(currentActor());
        p = policyRepo.save(p);
        audit(tid, null, null, "POLICY_UPDATED", "POLICY", p.getId(), null,
                "Updated IPD tariff policy: rule=" + p.getChargingRule() + ", cutoff=" + p.getCheckoutCutoffHour() + "h, grace=" + p.getGracePeriodHours() + "h");
        return mapPolicy(p);
    }

    // ─── Packages CRUD ───────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listPackages(boolean activeOnly) {
        Long tid = requireTenantId();
        List<IpdPackage> list = activeOnly
                ? packageRepo.findByTenantIdAndActiveTrueOrderByNameAsc(tid)
                : packageRepo.findByTenantIdOrderByNameAsc(tid);
        return list.stream().map(this::mapPackage).toList();
    }

    @Transactional
    public Map<String, Object> savePackage(Long id, Map<String, Object> req) {
        Long tid = requireTenantId();
        String code = clean(req.get("code"));
        String name = clean(req.get("name"));
        BigDecimal totalAmount = toBigDecimal(req.get("totalAmount"), null);
        if (code == null || name == null || totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Package code, name, and non-negative totalAmount are required.");
        }
        code = code.toUpperCase(Locale.ROOT);

        Optional<IpdPackage> dup = packageRepo.findByCodeIgnoreCaseAndTenantId(code, tid);
        if (dup.isPresent() && (id == null || !dup.get().getId().equals(id))) {
            throw new DuplicateResourceException("IPD Package", "code", code);
        }

        IpdPackage pkg;
        if (id != null) {
            pkg = packageRepo.findByIdAndTenantId(id, tid)
                    .orElseThrow(() -> new ResourceNotFoundException("IpdPackage", "id", id));
        } else {
            pkg = IpdPackage.builder().createdBy(currentActor()).build();
            pkg.setTenantId(tid);
        }
        pkg.setCode(code);
        pkg.setName(name);
        pkg.setDescription(clean(req.get("description")));
        pkg.setTotalAmount(totalAmount);
        pkg.setDurationDays(Math.max(1, toInt(req.get("durationDays"), 3)));
        pkg.setIncludedTypes(clean(req.get("includedTypes")));
        pkg.setExcludedTypes(clean(req.get("excludedTypes")));
        pkg.setRoomTypeCovered(clean(req.get("roomTypeCovered")));
        if (req.containsKey("active")) pkg.setActive(Boolean.TRUE.equals(req.get("active")));

        pkg = packageRepo.save(pkg);
        audit(tid, null, null, id == null ? "PACKAGE_CREATED" : "PACKAGE_UPDATED", "PACKAGE", pkg.getId(),
                pkg.getTotalAmount(), "Package " + pkg.getCode() + " (" + pkg.getName() + ")");
        return mapPackage(pkg);
    }

    // ─── Unified IPD Billing Dashboard ───────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> getDashboard(String statusFilter, String search) {
        Long tid = requireTenantId();
        List<IpdAdmission> admissions;
        if ("DISCHARGED".equalsIgnoreCase(statusFilter)) {
            admissions = admissionRepo.findByStatusAndTenantId(AdmissionStatus.DISCHARGED, tid);
        } else if ("ALL".equalsIgnoreCase(statusFilter)) {
            admissions = new ArrayList<>();
            admissions.addAll(admissionRepo.findByStatusAndTenantId(AdmissionStatus.ADMITTED, tid));
            admissions.addAll(admissionRepo.findByStatusAndTenantId(AdmissionStatus.DISCHARGED, tid));
        } else {
            admissions = admissionRepo.findByStatusAndTenantId(AdmissionStatus.ADMITTED, tid);
        }

        String q = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";

        BigDecimal totalRunningBills = BigDecimal.ZERO;
        BigDecimal totalAdvances = BigDecimal.ZERO;
        BigDecimal totalOutstanding = BigDecimal.ZERO;
        int totalPendingClearances = 0;
        int dischargingCount = 0;
        int icuCount = 0;

        List<Map<String, Object>> rows = new ArrayList<>();
        for (IpdAdmission adm : admissions) {
            Billing bill = billingRepo.findByIpdAdmissionIdAndTenantId(adm.getId(), tid).orElse(null);
            BedAllocation alloc = allocationRepo.findByAdmissionIdAndIsCurrentTrueAndTenantId(adm.getId(), tid).orElse(null);
            long pendingClr = clearanceRepo.countByAdmissionIdAndTenantIdAndStatus(adm.getId(), tid, "PENDING");

            BigDecimal gross = bill != null ? nz(bill.getTotalAmount()) : BigDecimal.ZERO;
            BigDecimal net = bill != null ? nz(bill.getNetAmount()) : BigDecimal.ZERO;
            BigDecimal paid = bill != null ? nz(bill.getPaidAmount()) : BigDecimal.ZERO;
            BigDecimal insAdj = bill != null ? nz(bill.getInsuranceAdjustment()) : BigDecimal.ZERO;
            BigDecimal outstanding = net.subtract(insAdj).subtract(paid).max(BigDecimal.ZERO);

            String patName = adm.getPatient().getFirstName() + " " + Optional.ofNullable(adm.getPatient().getLastName()).orElse("");
            String bedNum = alloc != null ? alloc.getBed().getBedNumber() : "—";
            String wardName = alloc != null ? alloc.getBed().getRoom().getWard().getName() : "—";
            String roomType = (alloc != null && alloc.getBed().getRoom().getRoomType() != null)
                    ? alloc.getBed().getRoom().getRoomType().name() : "—";

            if (adm.getStatus() == AdmissionStatus.ADMITTED) {
                totalRunningBills = totalRunningBills.add(net);
                totalAdvances = totalAdvances.add(paid);
                totalOutstanding = totalOutstanding.add(outstanding);
                totalPendingClearances += (int) pendingClr;
                if (adm.getDischargeInitiatedAt() != null || adm.isDischargeCleared()) dischargingCount++;
                if ("ICU".equals(roomType) || "NICU".equals(roomType)) icuCount++;
            }

            if (!q.isEmpty()) {
                String hay = (adm.getAdmissionNumber() + " " + patName + " " + adm.getPatient().getPatientCode()
                        + " " + bedNum + " " + wardName).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }

            LocalDateTime endRef = adm.getActualDischargeTime() != null ? adm.getActualDischargeTime() : LocalDateTime.now();
            long hours = Math.max(0, Duration.between(adm.getAdmissionTime(), endRef).toHours());
            long days = hours / 24;
            long remHours = hours % 24;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("admissionId", adm.getId());
            row.put("admissionNumber", adm.getAdmissionNumber());
            row.put("admissionType", adm.getAdmissionType() != null ? adm.getAdmissionType().name() : "DIRECT");
            row.put("status", adm.getStatus().name());
            row.put("patientId", adm.getPatient().getId());
            row.put("patientName", patName.trim());
            row.put("patientCode", adm.getPatient().getPatientCode());
            row.put("doctorName", adm.getPrimaryDoctor().getUser().getFullName());
            row.put("bedId", alloc != null ? alloc.getBed().getId() : null);
            row.put("bedNumber", bedNum);
            row.put("wardName", wardName);
            row.put("roomType", roomType);
            row.put("dailyRate", alloc != null ? nz(alloc.getDailyPriceAtTime()) : BigDecimal.ZERO);
            row.put("admissionTime", adm.getAdmissionTime() != null ? adm.getAdmissionTime().toString() : null);
            row.put("durationLabel", days + "d " + remHours + "h");
            row.put("durationDays", Math.max(1, days + (remHours > 0 ? 1 : 0)));
            row.put("payerType", adm.getPayerType() != null ? adm.getPayerType() : "CASH");
            row.put("packageId", adm.getPackageId());
            row.put("billingId", bill != null ? bill.getId() : null);
            row.put("invoiceNumber", bill != null ? bill.getInvoiceNumber() : null);
            row.put("paymentStatus", bill != null ? bill.getPaymentStatus().name() : "PENDING");
            row.put("grossAmount", gross);
            row.put("netAmount", net);
            row.put("insuranceAdjustment", insAdj);
            row.put("paidAmount", paid);
            row.put("outstandingAmount", outstanding);
            row.put("pendingClearances", pendingClr);
            row.put("dischargeCleared", adm.isDischargeCleared());
            row.put("dischargeType", adm.getDischargeType());
            row.put("dischargeInitiatedAt", adm.getDischargeInitiatedAt() != null ? adm.getDischargeInitiatedAt().toString() : null);
            row.put("invoiceGenerated", adm.isInvoiceGenerated());
            rows.add(row);
        }

        // Bed occupancy KPIs
        List<Bed> allBeds = bedRepo.findByTenantId(tid);
        long occupiedBeds = allBeds.stream().filter(b -> b.getStatus() == BedStatus.OCCUPIED).count();
        long reservedBeds = allBeds.stream().filter(b -> b.getStatus() == BedStatus.RESERVED).count();
        long availableBeds = allBeds.stream().filter(b -> b.getStatus() == BedStatus.AVAILABLE).count();

        List<Map<String, Object>> recentAudit = auditRepo
                .findByTenantIdOrderByCreatedAtDesc(tid, PageRequest.of(0, 20))
                .stream().map(this::mapAudit).toList();

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("admittedCount", admissionRepo.findByStatusAndTenantId(AdmissionStatus.ADMITTED, tid).size());
        kpis.put("icuCount", icuCount);
        kpis.put("totalBeds", allBeds.size());
        kpis.put("occupiedBeds", occupiedBeds);
        kpis.put("reservedBeds", reservedBeds);
        kpis.put("availableBeds", availableBeds);
        kpis.put("totalRunningBills", totalRunningBills);
        kpis.put("totalAdvances", totalAdvances);
        kpis.put("totalOutstanding", totalOutstanding);
        kpis.put("pendingClearances", totalPendingClearances);
        kpis.put("dischargingCount", dischargingCount);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kpis", kpis);
        out.put("admissions", rows);
        out.put("recentActivity", recentAudit);
        return out;
    }

    // ─── Full Patient IPD Billing Account (All 8 Tabs) ───────────────────────

    @Transactional
    public Map<String, Object> getAccount(Long admissionId) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        Billing bill = billingRepo.findByIpdAdmissionIdAndTenantId(admissionId, tid)
                .orElseThrow(() -> new ResourceNotFoundException("IPD Billing", "admissionId", admissionId));

        List<DischargeClearance> clearances = ensureClearances(adm, tid);
        List<BedAllocation> allocations = allocationRepo.findByAdmissionIdAndTenantIdOrderByStartTimeDesc(admissionId, tid);
        List<BedTransferLog> transfers = transferLogRepo.findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(admissionId, tid);
        List<Payment> payments = paymentRepo.findAllByBillingIdAndTenantIdOrderByTimestampDesc(bill.getId(), tid);
        List<BillingRefund> refunds = refundRepo.findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(admissionId, tid);
        List<IpdBillingAuditLog> audits = auditRepo.findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(admissionId, tid, PageRequest.of(0, 60));

        // Diagnostic orders for this patient since admission date
        List<DiagnosticOrder> diagOrders = diagnosticOrderRepo
                .findByTenantIdAndPatientIdOrderByOrderedAtDesc(tid, adm.getPatient().getId()).stream()
                .filter(o -> o.getStatus() != DiagnosticOrderStatus.CANCELLED)
                .toList();

        Set<String> billedDxKeys = bill.getItems().stream()
                .filter(i -> !Boolean.TRUE.equals(i.getReversed()) && i.getIdempotencyKey() != null && i.getIdempotencyKey().startsWith("DX:"))
                .map(BillingItem::getIdempotencyKey)
                .collect(Collectors.toSet());

        List<Map<String, Object>> investigations = diagOrders.stream().map(o -> {
            String key = "DX:" + tid + ":" + o.getId();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", o.getId());
            m.put("orderNumber", o.getOrderNumber());
            m.put("domain", o.getDomain() != null ? o.getDomain().name() : "");
            m.put("serviceName", o.getService().getName());
            m.put("serviceCode", o.getService().getCode());
            m.put("price", nz(o.getService().getBasePrice()));
            m.put("status", o.getStatus().name());
            m.put("paymentStatus", o.getPaymentStatus());
            m.put("orderedAt", o.getOrderedAt() != null ? o.getOrderedAt().toString() : null);
            m.put("billedToIpd", billedDxKeys.contains(key));
            return m;
        }).toList();

        IpdPackage activePkg = adm.getPackageId() != null
                ? packageRepo.findByIdAndTenantId(adm.getPackageId(), tid).orElse(null) : null;

        PreAuthRequest preAuth = adm.getPreAuthId() != null
                ? preAuthRepo.findById(adm.getPreAuthId()).orElse(null) : null;

        List<Map<String, Object>> itemsList = bill.getItems().stream()
                .sorted(Comparator.comparing(BillingItem::getId, Comparator.nullsLast(Comparator.naturalOrder())).reversed())
                .map(this::mapItem).toList();

        List<Map<String, Object>> pharmacyItems = itemsList.stream()
                .filter(m -> "MEDICINE".equals(m.get("itemType")) || "PHARMACY".equals(m.get("sourceModule")))
                .toList();

        // Category breakdown (active non-reversed, non-deposit items)
        Map<String, BigDecimal> categoryTotals = new LinkedHashMap<>();
        for (BillingItem i : bill.getItems()) {
            if (Boolean.TRUE.equals(i.getReversed()) || i.getItemType() == BillingItemType.DEPOSIT || i.getItemType() == BillingItemType.REFUND) continue;
            BigDecimal line = nz(i.getAmount()).multiply(BigDecimal.valueOf(i.getQuantity() != null ? i.getQuantity() : 1))
                    .subtract(nz(i.getDiscount()));
            categoryTotals.merge(i.getItemType().name(), line, BigDecimal::add);
        }

        BigDecimal totalRefunds = refunds.stream().map(r -> nz(r.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal net = nz(bill.getNetAmount());
        BigDecimal insAdj = nz(bill.getInsuranceAdjustment());
        BigDecimal paid = nz(bill.getPaidAmount());
        BigDecimal balance = net.subtract(insAdj).subtract(paid);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("grossAmount", nz(bill.getTotalAmount()));
        summary.put("discount", nz(bill.getDiscount()));
        summary.put("tax", nz(bill.getTax()));
        summary.put("netAmount", net);
        summary.put("insuranceAdjustment", insAdj);
        summary.put("patientPayable", net.subtract(insAdj).max(BigDecimal.ZERO));
        summary.put("paidAmount", paid);
        summary.put("totalRefunds", totalRefunds);
        summary.put("balanceAmount", balance.max(BigDecimal.ZERO));
        summary.put("refundableExcess", balance.compareTo(BigDecimal.ZERO) < 0 ? balance.abs() : BigDecimal.ZERO);
        summary.put("categoryTotals", categoryTotals);

        Map<String, Object> admMap = new LinkedHashMap<>();
        admMap.put("id", adm.getId());
        admMap.put("admissionNumber", adm.getAdmissionNumber());
        admMap.put("admissionType", adm.getAdmissionType().name());
        admMap.put("status", adm.getStatus().name());
        admMap.put("patientId", adm.getPatient().getId());
        admMap.put("patientName", (adm.getPatient().getFirstName() + " " + Optional.ofNullable(adm.getPatient().getLastName()).orElse("")).trim());
        admMap.put("patientCode", adm.getPatient().getPatientCode());
        admMap.put("phone", adm.getPatient().getPhone());
        admMap.put("doctorId", adm.getPrimaryDoctor().getId());
        admMap.put("doctorName", adm.getPrimaryDoctor().getUser().getFullName());
        admMap.put("admissionTime", adm.getAdmissionTime() != null ? adm.getAdmissionTime().toString() : null);
        admMap.put("actualDischargeTime", adm.getActualDischargeTime() != null ? adm.getActualDischargeTime().toString() : null);
        admMap.put("admissionNotes", adm.getAdmissionNotes());
        admMap.put("primaryDiagnosis", adm.getPrimaryDiagnosis());
        admMap.put("referralSource", adm.getReferralSource());
        admMap.put("payerType", adm.getPayerType() != null ? adm.getPayerType() : "CASH");
        admMap.put("corporateName", adm.getCorporateName());
        admMap.put("packageId", adm.getPackageId());
        admMap.put("preAuthId", adm.getPreAuthId());
        admMap.put("dischargeType", adm.getDischargeType());
        admMap.put("dischargeSummary", adm.getDischargeSummary());
        admMap.put("dischargeCleared", adm.isDischargeCleared());
        admMap.put("dischargeInitiatedAt", adm.getDischargeInitiatedAt() != null ? adm.getDischargeInitiatedAt().toString() : null);
        admMap.put("dischargeCancelledReason", adm.getDischargeCancelledReason());
        admMap.put("departedAt", adm.getDepartedAt() != null ? adm.getDepartedAt().toString() : null);
        admMap.put("invoiceGenerated", adm.isInvoiceGenerated());
        admMap.put("billingId", bill.getId());
        admMap.put("invoiceNumber", bill.getInvoiceNumber());
        admMap.put("paymentStatus", bill.getPaymentStatus().name());
        admMap.put("discountApproved", bill.getDiscountApproved());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("admission", admMap);
        out.put("summary", summary);
        out.put("policy", mapPolicy(getOrCreatePolicy(tid)));
        out.put("packageInfo", activePkg != null ? mapPackage(activePkg) : null);
        out.put("preAuth", preAuth != null ? Map.of(
                "id", preAuth.getId(),
                "status", preAuth.getStatus() != null ? preAuth.getStatus().name() : "",
                "approvedAmount", nz(preAuth.getApprovedAmount()),
                "requestedAmount", nz(preAuth.getEstimatedAmount())
        ) : null);
        out.put("items", itemsList);
        out.put("pharmacyItems", pharmacyItems);
        out.put("investigations", investigations);
        out.put("allocations", allocations.stream().map(this::mapAllocation).toList());
        out.put("transfers", transfers.stream().map(this::mapTransfer).toList());
        out.put("payments", payments.stream().map(this::mapPayment).toList());
        out.put("refunds", refunds.stream().map(this::mapRefund).toList());
        out.put("clearances", clearances.stream().map(this::mapClearance).toList());
        out.put("auditLogs", audits.stream().map(this::mapAudit).toList());
        return out;
    }

    // ─── Advanced Bed Transfer (Upgrade / Downgrade / ICU / Temp-OT / Reserve) ─

    @Transactional
    public Map<String, Object> advancedTransfer(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        if (adm.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new IllegalStateException("Cannot transfer bed for a discharged admission.");
        }
        Long targetBedId = req.get("targetBedId") != null ? Long.parseLong(String.valueOf(req.get("targetBedId"))) : null;
        if (targetBedId == null) throw new IllegalArgumentException("targetBedId is required.");

        String transferType = Optional.ofNullable(clean(req.get("transferType"))).orElse("AUTO").toUpperCase(Locale.ROOT);
        boolean reservePrev = Boolean.TRUE.equals(req.get("reservePreviousBed"));
        String reason = clean(req.get("reason"));

        BedAllocation activeAlloc = allocationRepo.findByAdmissionIdAndIsCurrentTrueAndTenantId(admissionId, tid)
                .orElseThrow(() -> new ResourceNotFoundException("Active Bed Allocation", "admissionId", admissionId));
        Bed oldBed = activeAlloc.getBed();
        if (oldBed.getId().equals(targetBedId)) {
            throw new IllegalArgumentException("Patient is already allocated to this bed.");
        }

        // Lock both beds in deterministic ID order to avoid deadlocks
        long firstId = Math.min(oldBed.getId(), targetBedId);
        long secondId = Math.max(oldBed.getId(), targetBedId);
        Bed b1 = bedRepo.findByIdAndTenantIdForUpdate(firstId, tid)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", firstId));
        Bed b2 = bedRepo.findByIdAndTenantIdForUpdate(secondId, tid)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", secondId));
        Bed lockedOld = b1.getId().equals(oldBed.getId()) ? b1 : b2;
        Bed newBed = b1.getId().equals(targetBedId) ? b1 : b2;

        if (newBed.getStatus() != BedStatus.AVAILABLE && newBed.getStatus() != BedStatus.CLEANING && newBed.getStatus() != BedStatus.RESERVED) {
            throw new InvalidStateTransitionException("Bed Allocation", newBed.getStatus().name(), "OCCUPIED");
        }

        IpdBillingPolicy policy = getOrCreatePolicy(tid);
        if (reservePrev && !Boolean.TRUE.equals(policy.getAllowTempBedReservation())) {
            throw new IllegalStateException("Temporary bed reservation is disabled by hospital IPD policy.");
        }

        activeAlloc.setIsCurrent(false);
        activeAlloc.setEndTime(LocalDateTime.now());
        activeAlloc.setTransferReason(reason != null ? reason : ("Transferred to " + newBed.getBedNumber()));
        allocationRepo.save(activeAlloc);

        lockedOld.setStatus(reservePrev ? BedStatus.RESERVED : BedStatus.CLEANING);
        bedRepo.save(lockedOld);

        newBed.setStatus(BedStatus.OCCUPIED);
        bedRepo.save(newBed);

        BigDecimal oldRate = nz(activeAlloc.getDailyPriceAtTime());
        BigDecimal newRate = "TEMP_OT".equals(transferType)
                ? oldRate // Keep base room tariff while in temporary OT
                : catalogResolver.resolveBedCharge(newBed.getRoom().getRoomType(), tid).getPrice();

        BedAllocation newAlloc = BedAllocation.builder()
                .admission(adm)
                .bed(newBed)
                .startTime(LocalDateTime.now())
                .isCurrent(true)
                .dailyPriceAtTime(newRate)
                .nursingChargeAtTime(activeAlloc.getNursingChargeAtTime())
                .dietChargeAtTime(activeAlloc.getDietChargeAtTime())
                .build();
        newAlloc.setTenantId(tid);
        newAlloc = allocationRepo.save(newAlloc);

        if ("AUTO".equals(transferType)) {
            if (newBed.getRoom().getRoomType() == BedType.ICU || newBed.getRoom().getRoomType() == BedType.NICU) {
                transferType = "ICU";
            } else if (newRate.compareTo(oldRate) > 0) transferType = "UPGRADE";
            else if (newRate.compareTo(oldRate) < 0) transferType = "DOWNGRADE";
            else transferType = "LATERAL";
        }

        Billing bill = billingRepo.findByIpdAdmissionIdAndTenantId(admissionId, tid).orElse(null);
        BigDecimal differential = BigDecimal.ZERO;
        Long postedItemId = null;

        if (bill != null && bill.getPaymentStatus() != PaymentStatus.PAID) {
            LocalDate today = LocalDate.now();
            String dateMarker = today.toString();
            BigDecimal billedToday = bill.getItems().stream()
                    .filter(i -> !Boolean.TRUE.equals(i.getReversed()))
                    .filter(i -> i.getItemType() == BillingItemType.BED_CHARGE || i.getItemType() == BillingItemType.ICU_CHARGE)
                    .filter(i -> (i.getCreatedAt() != null && i.getCreatedAt().toLocalDate().equals(today))
                            || (i.getDescription() != null && i.getDescription().contains(dateMarker)))
                    .map(i -> nz(i.getAmount()).multiply(BigDecimal.valueOf(i.getQuantity() != null ? i.getQuantity() : 1)))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal baseline = billedToday.max(oldRate);
            String desc;
            if (!"TEMP_OT".equals(transferType) && !"RETURN_FROM_OT".equals(transferType) && newRate.compareTo(baseline) > 0) {
                differential = newRate.subtract(baseline);
                desc = "Bed Upgrade (" + transferType + "): " + lockedOld.getBedNumber() + " → " + newBed.getBedNumber()
                        + " [Rate diff: ₹" + differential + " - " + dateMarker + "]";
            } else if ("TEMP_OT".equals(transferType)) {
                desc = "Temp OT Transfer: " + lockedOld.getBedNumber() + " → " + newBed.getBedNumber()
                        + (reservePrev ? " [Previous bed RESERVED]" : "") + " - " + dateMarker;
            } else if (newRate.compareTo(oldRate) < 0) {
                desc = "Bed Step-Down: " + lockedOld.getBedNumber() + " → " + newBed.getBedNumber()
                        + " [Effective next cycle: ₹" + newRate + "/d - " + dateMarker + "]";
            } else {
                desc = "Bed Transfer (" + transferType + "): " + lockedOld.getBedNumber() + " → " + newBed.getBedNumber()
                        + " - " + dateMarker;
            }

            BillingItem item = BillingItem.builder()
                    .billing(bill)
                    .description(desc)
                    .amount(differential)
                    .quantity(1)
                    .itemType("ICU".equals(transferType) ? BillingItemType.ICU_CHARGE : BillingItemType.BED_CHARGE)
                    .sourceModule("TRANSFER")
                    .sourceRefId(String.valueOf(newAlloc.getId()))
                    .createdByName(currentActor())
                    .build();
            bill.getItems().add(item);
            recalculateBill(bill);
            bill = billingRepo.save(bill);
            postedItemId = item.getId();
        }

        BedTransferLog tLog = BedTransferLog.builder()
                .admission(adm)
                .fromBed(lockedOld)
                .toBed(newBed)
                .transferType(transferType)
                .status("CONFIRMED")
                .fromDailyRate(oldRate)
                .toDailyRate(newRate)
                .differentialPosted(differential)
                .billingItemId(postedItemId)
                .previousBedReserved(reservePrev)
                .reason(reason)
                .initiatedBy(currentActor())
                .build();
        tLog.setTenantId(tid);
        tLog = transferLogRepo.save(tLog);

        audit(tid, admissionId, bill != null ? bill.getId() : null, "BED_TRANSFER_" + transferType,
                "TRANSFER", tLog.getId(), differential,
                lockedOld.getBedNumber() + " → " + newBed.getBedNumber()
                        + (reservePrev ? " (prev RESERVED)" : "")
                        + " · diff ₹" + differential);

        return mapTransfer(tLog);
    }

    @Transactional
    public Map<String, Object> swapBeds(Long admissionIdA, Long admissionIdB, String reason) {
        Long tid = requireTenantId();
        if (admissionIdA == null || admissionIdB == null || admissionIdA.equals(admissionIdB)) {
            throw new IllegalArgumentException("Two distinct active admissions are required for a bed swap.");
        }
        IpdAdmission admA = requireAdmission(admissionIdA, tid);
        IpdAdmission admB = requireAdmission(admissionIdB, tid);
        if (admA.getStatus() != AdmissionStatus.ADMITTED || admB.getStatus() != AdmissionStatus.ADMITTED) {
            throw new IllegalStateException("Both patients must be actively admitted to swap beds.");
        }

        BedAllocation allocA = allocationRepo.findByAdmissionIdAndIsCurrentTrueAndTenantId(admissionIdA, tid)
                .orElseThrow(() -> new ResourceNotFoundException("Active Bed Allocation", "admissionId", admissionIdA));
        BedAllocation allocB = allocationRepo.findByAdmissionIdAndIsCurrentTrueAndTenantId(admissionIdB, tid)
                .orElseThrow(() -> new ResourceNotFoundException("Active Bed Allocation", "admissionId", admissionIdB));

        Bed bedA = allocA.getBed();
        Bed bedB = allocB.getBed();
        BigDecimal rateA = nz(allocA.getDailyPriceAtTime());
        BigDecimal rateB = nz(allocB.getDailyPriceAtTime());
        LocalDateTime now = LocalDateTime.now();

        allocA.setIsCurrent(false);
        allocA.setEndTime(now);
        allocA.setTransferReason("Swapped with " + admB.getAdmissionNumber());
        allocationRepo.save(allocA);

        allocB.setIsCurrent(false);
        allocB.setEndTime(now);
        allocB.setTransferReason("Swapped with " + admA.getAdmissionNumber());
        allocationRepo.save(allocB);

        BedAllocation newAllocA = BedAllocation.builder()
                .admission(admA).bed(bedB).startTime(now).isCurrent(true)
                .dailyPriceAtTime(rateB).nursingChargeAtTime(allocA.getNursingChargeAtTime()).dietChargeAtTime(allocA.getDietChargeAtTime())
                .build();
        newAllocA.setTenantId(tid);
        allocationRepo.save(newAllocA);

        BedAllocation newAllocB = BedAllocation.builder()
                .admission(admB).bed(bedA).startTime(now).isCurrent(true)
                .dailyPriceAtTime(rateA).nursingChargeAtTime(allocB.getNursingChargeAtTime()).dietChargeAtTime(allocB.getDietChargeAtTime())
                .build();
        newAllocB.setTenantId(tid);
        allocationRepo.save(newAllocB);

        BedTransferLog logA = BedTransferLog.builder()
                .admission(admA).fromBed(bedA).toBed(bedB).transferType("SWAP").status("CONFIRMED")
                .fromDailyRate(rateA).toDailyRate(rateB).differentialPosted(BigDecimal.ZERO)
                .swapPairAdmissionId(admB.getId()).reason(reason).initiatedBy(currentActor()).build();
        logA.setTenantId(tid);
        transferLogRepo.save(logA);

        BedTransferLog logB = BedTransferLog.builder()
                .admission(admB).fromBed(bedB).toBed(bedA).transferType("SWAP").status("CONFIRMED")
                .fromDailyRate(rateB).toDailyRate(rateA).differentialPosted(BigDecimal.ZERO)
                .swapPairAdmissionId(admA.getId()).reason(reason).initiatedBy(currentActor()).build();
        logB.setTenantId(tid);
        transferLogRepo.save(logB);

        audit(tid, admA.getId(), null, "BED_SWAP", "TRANSFER", logA.getId(), BigDecimal.ZERO,
                "Swapped Bed " + bedA.getBedNumber() + " ↔ " + bedB.getBedNumber() + " with " + admB.getAdmissionNumber());
        audit(tid, admB.getId(), null, "BED_SWAP", "TRANSFER", logB.getId(), BigDecimal.ZERO,
                "Swapped Bed " + bedB.getBedNumber() + " ↔ " + bedA.getBedNumber() + " with " + admA.getAdmissionNumber());

        return Map.of("swapped", true, "admissionA", admA.getAdmissionNumber(), "admissionB", admB.getAdmissionNumber(),
                "bedA", bedB.getBedNumber(), "bedB", bedA.getBedNumber());
    }

    @Transactional
    public Map<String, Object> cancelTransfer(Long transferLogId, String reason) {
        Long tid = requireTenantId();
        BedTransferLog tLog = transferLogRepo.findByIdAndTenantId(transferLogId, tid)
                .orElseThrow(() -> new ResourceNotFoundException("BedTransferLog", "id", transferLogId));
        if ("CANCELLED".equals(tLog.getStatus())) {
            throw new IllegalStateException("Transfer is already cancelled.");
        }
        if ("SWAP".equals(tLog.getTransferType())) {
            throw new IllegalStateException("Bed swaps must be undone by performing another swap.");
        }

        IpdAdmission adm = tLog.getAdmission();
        BedAllocation currentAlloc = allocationRepo.findByAdmissionIdAndIsCurrentTrueAndTenantId(adm.getId(), tid)
                .orElseThrow(() -> new ResourceNotFoundException("Active Bed Allocation", "admissionId", adm.getId()));

        if (!currentAlloc.getBed().getId().equals(tLog.getToBed().getId())) {
            throw new IllegalStateException("Only the most recent transfer can be cancelled.");
        }

        Bed oldBed = bedRepo.findByIdAndTenantIdForUpdate(tLog.getFromBed().getId(), tid)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", tLog.getFromBed().getId()));
        Bed wrongBed = bedRepo.findByIdAndTenantIdForUpdate(tLog.getToBed().getId(), tid)
                .orElseThrow(() -> new ResourceNotFoundException("Bed", "id", tLog.getToBed().getId()));

        if (oldBed.getStatus() == BedStatus.OCCUPIED) {
            throw new IllegalStateException("Previous bed " + oldBed.getBedNumber() + " is already occupied by another patient.");
        }

        currentAlloc.setIsCurrent(false);
        currentAlloc.setEndTime(LocalDateTime.now());
        currentAlloc.setTransferReason("Transfer cancelled: " + Optional.ofNullable(reason).orElse(""));
        allocationRepo.save(currentAlloc);

        wrongBed.setStatus(BedStatus.CLEANING);
        bedRepo.save(wrongBed);
        oldBed.setStatus(BedStatus.OCCUPIED);
        bedRepo.save(oldBed);

        BedAllocation restored = BedAllocation.builder()
                .admission(adm).bed(oldBed).startTime(LocalDateTime.now()).isCurrent(true)
                .dailyPriceAtTime(tLog.getFromDailyRate())
                .nursingChargeAtTime(currentAlloc.getNursingChargeAtTime())
                .dietChargeAtTime(currentAlloc.getDietChargeAtTime())
                .build();
        restored.setTenantId(tid);
        allocationRepo.save(restored);

        // Reverse posted differential immutably if any
        Billing bill = billingRepo.findByIpdAdmissionIdAndTenantId(adm.getId(), tid).orElse(null);
        if (bill != null && tLog.getBillingItemId() != null) {
            itemRepo.findById(tLog.getBillingItemId()).ifPresent(orig -> {
                if (!Boolean.TRUE.equals(orig.getReversed())) {
                    reverseChargeInternal(bill, orig, "Transfer cancelled: " + Optional.ofNullable(reason).orElse(""), tid, adm.getId());
                }
            });
        }

        tLog.setStatus("CANCELLED");
        tLog.setCancelledBy(currentActor());
        tLog.setCancelledReason(reason);
        tLog.setCancelledAt(LocalDateTime.now());
        transferLogRepo.save(tLog);

        audit(tid, adm.getId(), bill != null ? bill.getId() : null, "BED_TRANSFER_CANCELLED",
                "TRANSFER", tLog.getId(), tLog.getDifferentialPosted().negate(),
                "Cancelled transfer " + wrongBed.getBedNumber() + " → restored " + oldBed.getBedNumber());

        return mapTransfer(tLog);
    }

    // ─── Source-Linked Charges & Immutable Reversals ─────────────────────────

    @Transactional
    public Map<String, Object> postCharge(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        if (adm.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new IllegalStateException("Cannot add charges to a discharged admission.");
        }
        Billing bill = requireBillForAdmission(admissionId, tid);

        String idempKey = clean(req.get("idempotencyKey"));
        if (idempKey != null) {
            Optional<BillingItem> existing = itemRepo.findByIdempotencyKey(idempKey);
            if (existing.isPresent()) {
                return mapItem(existing.get()); // Idempotent return — no duplicate charge!
            }
        }

        String desc = clean(req.get("description"));
        BigDecimal amount = toBigDecimal(req.get("amount"), null);
        int qty = Math.max(1, toInt(req.get("quantity"), 1));
        if (desc == null || amount == null) {
            throw new IllegalArgumentException("description and amount are required.");
        }
        String typeStr = Optional.ofNullable(clean(req.get("itemType"))).orElse("OTHER").toUpperCase(Locale.ROOT);
        BillingItemType itemType;
        try { itemType = BillingItemType.valueOf(typeStr); }
        catch (Exception e) { itemType = BillingItemType.OTHER; }

        String sourceModule = Optional.ofNullable(clean(req.get("sourceModule"))).orElse("MANUAL").toUpperCase(Locale.ROOT);
        String sourceRefId = clean(req.get("sourceRefId"));

        // Package coverage check (never drops exclusions!)
        boolean pkgCovered = false;
        if (adm.getPackageId() != null) {
            IpdPackage pkg = packageRepo.findByIdAndTenantId(adm.getPackageId(), tid).orElse(null);
            if (pkg != null && isCoveredByPackage(pkg, itemType)) {
                pkgCovered = true;
            }
        }

        BillingItem item = BillingItem.builder()
                .billing(bill)
                .description(desc)
                .amount(pkgCovered ? BigDecimal.ZERO : amount)
                .quantity(qty)
                .itemType(itemType)
                .idempotencyKey(idempKey)
                .sourceModule(sourceModule)
                .sourceRefId(sourceRefId)
                .packageCovered(pkgCovered)
                .createdByName(currentActor())
                .build();
        bill.getItems().add(item);
        recalculateBill(bill);
        billingRepo.save(bill);

        audit(tid, admissionId, bill.getId(), amount.compareTo(BigDecimal.ZERO) < 0 ? "CHARGE_CREDIT_RETURN" : "CHARGE_POSTED",
                "BILLING_ITEM", item.getId(), amount.multiply(BigDecimal.valueOf(qty)),
                sourceModule + ": " + desc + (pkgCovered ? " [PACKAGE COVERED]" : ""));
        return mapItem(item);
    }

    @Transactional
    public Map<String, Object> reverseCharge(Long admissionId, Long itemId, String reason) {
        Long tid = requireTenantId();
        requireAdmission(admissionId, tid);
        Billing bill = requireBillForAdmission(admissionId, tid);
        BillingItem orig = itemRepo.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("BillingItem", "id", itemId));
        if (!orig.getBilling().getId().equals(bill.getId())) {
            throw new IllegalArgumentException("Billing item does not belong to this admission.");
        }
        if (Boolean.TRUE.equals(orig.getReversed())) {
            throw new IllegalStateException("This charge has already been reversed.");
        }
        BillingItem rev = reverseChargeInternal(bill, orig, reason, tid, admissionId);
        return mapItem(rev);
    }

    private BillingItem reverseChargeInternal(Billing bill, BillingItem orig, String reason, Long tid, Long admissionId) {
        String r = (reason != null && !reason.isBlank()) ? reason.trim() : "Authorized reversal";
        orig.setReversed(true);
        orig.setReversalReason(r);
        orig.setReversedBy(currentActor());
        orig.setReversedAt(LocalDateTime.now());
        itemRepo.save(orig);

        BigDecimal negAmt = nz(orig.getAmount()).negate();
        BillingItem rev = BillingItem.builder()
                .billing(bill)
                .description("REVERSAL: " + orig.getDescription() + " (" + r + ")")
                .amount(negAmt)
                .quantity(orig.getQuantity() != null ? orig.getQuantity() : 1)
                .itemType(orig.getItemType())
                .sourceModule(orig.getSourceModule())
                .reversalOfItemId(orig.getId())
                .idempotencyKey("REV:" + tid + ":" + orig.getId())
                .createdByName(currentActor())
                .build();
        bill.getItems().add(rev);
        recalculateBill(bill);
        billingRepo.save(bill);

        audit(tid, admissionId, bill.getId(), "CHARGE_REVERSED", "BILLING_ITEM", orig.getId(),
                negAmt.multiply(BigDecimal.valueOf(rev.getQuantity())),
                "Reversed #" + orig.getId() + " (" + orig.getDescription() + ") · " + r);
        return rev;
    }

    @Transactional
    public Map<String, Object> syncDiagnosticOrders(Long admissionId) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        Billing bill = requireBillForAdmission(admissionId, tid);

        List<DiagnosticOrder> orders = diagnosticOrderRepo
                .findByTenantIdAndPatientIdOrderByOrderedAtDesc(tid, adm.getPatient().getId()).stream()
                .filter(o -> o.getStatus() != DiagnosticOrderStatus.CANCELLED)
                .filter(o -> !"PAID".equalsIgnoreCase(o.getPaymentStatus()))
                .toList();

        int added = 0;
        for (DiagnosticOrder o : orders) {
            String key = "DX:" + tid + ":" + o.getId();
            if (itemRepo.findByIdempotencyKey(key).isPresent()) continue;
            BigDecimal price = nz(o.getService().getBasePrice());
            if (price.compareTo(BigDecimal.ZERO) <= 0) continue;

            BillingItemType type = o.getDomain() == DiagnosticDomain.RADIOLOGY_IMAGING
                    ? BillingItemType.RADIOLOGY : BillingItemType.LAB;
            boolean pkgCovered = false;
            if (adm.getPackageId() != null) {
                IpdPackage pkg = packageRepo.findByIdAndTenantId(adm.getPackageId(), tid).orElse(null);
                if (pkg != null && isCoveredByPackage(pkg, type)) pkgCovered = true;
            }

            bill.getItems().add(BillingItem.builder()
                    .billing(bill)
                    .description(o.getService().getName() + " (" + o.getOrderNumber() + ")")
                    .amount(pkgCovered ? BigDecimal.ZERO : price)
                    .quantity(1)
                    .itemType(type)
                    .idempotencyKey(key)
                    .sourceModule(type == BillingItemType.RADIOLOGY ? "RADIOLOGY" : "LAB")
                    .sourceRefId(String.valueOf(o.getId()))
                    .packageCovered(pkgCovered)
                    .createdByName(currentActor())
                    .build());
            added++;
        }

        if (added > 0) {
            recalculateBill(bill);
            billingRepo.save(bill);
            audit(tid, admissionId, bill.getId(), "DIAGNOSTICS_SYNCED", "BILLING", bill.getId(), null,
                    "Synced " + added + " unbilled diagnostic order(s) into IPD bill");
        }
        return Map.of("syncedCount", added, "netAmount", nz(bill.getNetAmount()));
    }

    // ─── Payments, Deposits & Refunds ────────────────────────────────────────

    @Transactional
    public Map<String, Object> recordPayment(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        Billing bill = requireBillForAdmission(admissionId, tid);

        String idempKey = clean(req.get("idempotencyKey"));
        if (idempKey != null) {
            Optional<Payment> existing = paymentRepo.findByIdempotencyKey(idempKey);
            if (existing.isPresent()) return mapPayment(existing.get());
        }

        BigDecimal amount = toBigDecimal(req.get("amount"), null);
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Payment amount must be greater than zero.");
        }
        String payType = Optional.ofNullable(clean(req.get("paymentType"))).orElse("PAYMENT").toUpperCase(Locale.ROOT);
        if (!Set.of("DEPOSIT", "PAYMENT").contains(payType)) payType = "PAYMENT";

        PaymentMethod method;
        try {
            method = PaymentMethod.valueOf(Optional.ofNullable(clean(req.get("method"))).orElse("CASH").toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            method = PaymentMethod.CASH;
        }
        String refNo = clean(req.get("referenceNumber"));
        String notes = clean(req.get("notes"));
        String receiptNo = ("DEPOSIT".equals(payType) ? "DEP-" : "RCP-") + System.currentTimeMillis() % 1_000_000_000L;

        Payment pay = Payment.builder()
                .patient(adm.getPatient())
                .billing(bill)
                .amount(amount)
                .method(method)
                .paymentType(payType)
                .referenceNumber(refNo)
                .receiptNumber(receiptNo)
                .notes(notes)
                .idempotencyKey(idempKey)
                .build();
        pay.setTenantId(tid);
        pay = paymentRepo.save(pay);

        bill.setPaidAmount(nz(bill.getPaidAmount()).add(amount));
        bill.setPaymentMethod(method);
        updatePaymentStatus(bill);
        billingRepo.save(bill);

        audit(tid, admissionId, bill.getId(), "DEPOSIT".equals(payType) ? "DEPOSIT_COLLECTED" : "PAYMENT_COLLECTED",
                "PAYMENT", pay.getId(), amount,
                payType + " via " + method + " (Receipt: " + receiptNo + ")" + (refNo != null ? " Ref: " + refNo : ""));
        return mapPayment(pay);
    }

    @Transactional
    public Map<String, Object> processRefund(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        Billing bill = requireBillForAdmission(admissionId, tid);

        String idempKey = clean(req.get("idempotencyKey"));
        if (idempKey != null) {
            Optional<BillingRefund> existing = refundRepo.findByIdempotencyKey(idempKey);
            if (existing.isPresent()) return mapRefund(existing.get());
        }

        BigDecimal amount = toBigDecimal(req.get("amount"), null);
        String reason = clean(req.get("reason"));
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Refund amount must be greater than zero.");
        }
        if (reason == null) {
            throw new IllegalArgumentException("Refund reason is required for audit trail.");
        }
        if (amount.compareTo(nz(bill.getPaidAmount())) > 0) {
            throw new IllegalArgumentException("Refund amount (₹" + amount + ") cannot exceed total paid amount (₹" + nz(bill.getPaidAmount()) + ").");
        }

        PaymentMethod method;
        try {
            method = PaymentMethod.valueOf(Optional.ofNullable(clean(req.get("method"))).orElse("CASH").toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            method = PaymentMethod.CASH;
        }
        String refNo = clean(req.get("referenceNumber"));
        String refundNo = "RFD-" + System.currentTimeMillis() % 1_000_000_000L;

        BillingRefund refund = BillingRefund.builder()
                .refundNumber(refundNo)
                .billing(bill)
                .admission(adm)
                .amount(amount)
                .method(method)
                .referenceNumber(refNo)
                .reason(reason)
                .processedBy(currentActor())
                .idempotencyKey(idempKey)
                .build();
        refund.setTenantId(tid);
        refund = refundRepo.save(refund);

        // Record immutable negative ledger entry in Payment
        Payment revPay = Payment.builder()
                .patient(adm.getPatient())
                .billing(bill)
                .amount(amount.negate())
                .method(method)
                .paymentType("REFUND")
                .referenceNumber(refNo)
                .receiptNumber(refundNo)
                .notes("Refund: " + reason)
                .idempotencyKey(idempKey != null ? ("PAY_" + idempKey) : null)
                .build();
        revPay.setTenantId(tid);
        paymentRepo.save(revPay);

        bill.setPaidAmount(nz(bill.getPaidAmount()).subtract(amount).max(BigDecimal.ZERO));
        updatePaymentStatus(bill);
        billingRepo.save(bill);

        audit(tid, admissionId, bill.getId(), "REFUND_PROCESSED", "REFUND", refund.getId(), amount.negate(),
                "Refund " + refundNo + " via " + method + " · " + reason);
        return mapRefund(refund);
    }

    // ─── Payer / Insurance / Corporate / Package Configuration ───────────────

    @Transactional
    public Map<String, Object> updatePayer(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        Billing bill = requireBillForAdmission(admissionId, tid);

        String payerType = clean(req.get("payerType"));
        if (payerType != null) {
            String u = payerType.toUpperCase(Locale.ROOT);
            if (!VALID_PAYER_TYPES.contains(u)) {
                throw new IllegalArgumentException("Invalid payerType. Allowed: " + VALID_PAYER_TYPES);
            }
            adm.setPayerType(u);
        }
        if (req.containsKey("corporateName")) adm.setCorporateName(clean(req.get("corporateName")));
        if (req.containsKey("referralSource")) adm.setReferralSource(clean(req.get("referralSource")));
        if (req.containsKey("primaryDiagnosis")) adm.setPrimaryDiagnosis(clean(req.get("primaryDiagnosis")));
        if (req.containsKey("insuranceAdjustment")) {
            BigDecimal adj = toBigDecimal(req.get("insuranceAdjustment"), BigDecimal.ZERO).max(BigDecimal.ZERO);
            bill.setInsuranceAdjustment(adj);
            updatePaymentStatus(bill);
            billingRepo.save(bill);
        }
        if (req.containsKey("packageId")) {
            Long newPkgId = req.get("packageId") != null && !String.valueOf(req.get("packageId")).isBlank()
                    ? Long.parseLong(String.valueOf(req.get("packageId"))) : null;
            adm.setPackageId(newPkgId);
            if (newPkgId != null) {
                IpdPackage pkg = packageRepo.findByIdAndTenantId(newPkgId, tid)
                        .orElseThrow(() -> new ResourceNotFoundException("IpdPackage", "id", newPkgId));
                String pkgKey = "PKG:" + tid + ":" + admissionId + ":" + pkg.getId();
                if (itemRepo.findByIdempotencyKey(pkgKey).isEmpty()) {
                    bill.getItems().add(BillingItem.builder()
                            .billing(bill)
                            .description("IPD Package: " + pkg.getName() + " (" + pkg.getCode() + ")")
                            .amount(pkg.getTotalAmount())
                            .quantity(1)
                            .itemType(BillingItemType.PACKAGE)
                            .idempotencyKey(pkgKey)
                            .sourceModule("PACKAGE")
                            .sourceRefId(String.valueOf(pkg.getId()))
                            .createdByName(currentActor())
                            .build());
                    recalculateBill(bill);
                    billingRepo.save(bill);
                }
            }
        }
        admissionRepo.save(adm);
        audit(tid, admissionId, bill.getId(), "PAYER_UPDATED", "ADMISSION", adm.getId(), bill.getInsuranceAdjustment(),
                "Payer=" + adm.getPayerType() + ", pkg=" + adm.getPackageId() + ", insAdj=₹" + bill.getInsuranceAdjustment());
        return Map.of("payerType", adm.getPayerType(), "packageId", adm.getPackageId() != null ? adm.getPackageId() : "",
                "insuranceAdjustment", nz(bill.getInsuranceAdjustment()));
    }

    // ─── Discharge Clearances & Lifecycle ────────────────────────────────────

    @Transactional
    public Map<String, Object> updateClearance(Long admissionId, String department, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        ensureClearances(adm, tid);

        String dept = department.trim().toUpperCase(Locale.ROOT);
        DischargeClearance clr = clearanceRepo.findByAdmissionIdAndDepartmentAndTenantId(admissionId, dept, tid)
                .orElseThrow(() -> new ResourceNotFoundException("DischargeClearance", "department", dept));

        String status = Optional.ofNullable(clean(req.get("status"))).orElse("CLEARED").toUpperCase(Locale.ROOT);
        if (!VALID_CLEARANCE_STATUS.contains(status)) {
            throw new IllegalArgumentException("Invalid clearance status. Allowed: " + VALID_CLEARANCE_STATUS);
        }
        clr.setStatus(status);
        clr.setRemarks(clean(req.get("remarks")));
        if (req.containsKey("pendingAmount")) {
            clr.setPendingAmount(toBigDecimal(req.get("pendingAmount"), BigDecimal.ZERO).max(BigDecimal.ZERO));
        }
        if ("CLEARED".equals(status) || "NOT_APPLICABLE".equals(status)) {
            clr.setClearedBy(currentActor());
            clr.setClearedAt(LocalDateTime.now());
        } else {
            clr.setClearedBy(null);
            clr.setClearedAt(null);
        }
        clr = clearanceRepo.save(clr);

        audit(tid, admissionId, null, "CLEARANCE_" + status, "CLEARANCE", clr.getId(), clr.getPendingAmount(),
                dept + " → " + status + (clr.getRemarks() != null ? " · " + clr.getRemarks() : ""));
        return mapClearance(clr);
    }

    @Transactional
    public Map<String, Object> initiateDischarge(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        if (adm.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new IllegalStateException("Patient is already discharged.");
        }
        String type = Optional.ofNullable(clean(req.get("dischargeType"))).orElse("NORMAL").toUpperCase(Locale.ROOT);
        if (!VALID_DISCHARGE_TYPES.contains(type)) {
            throw new IllegalArgumentException("Invalid dischargeType. Allowed: " + VALID_DISCHARGE_TYPES);
        }
        adm.setDischargeType(type);
        adm.setDischargeSummary(clean(req.get("summary")));
        adm.setDischargeInitiatedAt(LocalDateTime.now());
        adm.setDischargeCleared(true);
        adm.setDischargeCancelledReason(null);
        admissionRepo.save(adm);
        ensureClearances(adm, tid);

        audit(tid, admissionId, null, "DISCHARGE_INITIATED", "ADMISSION", adm.getId(), null,
                "Discharge initiated (" + type + ")");
        return Map.of("dischargeType", type, "dischargeInitiatedAt", adm.getDischargeInitiatedAt().toString());
    }

    @Transactional
    public Map<String, Object> cancelDischarge(Long admissionId, String reason) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        if (adm.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new IllegalStateException("Cannot cancel a discharge after patient departure is confirmed.");
        }
        adm.setDischargeCleared(false);
        adm.setDischargeInitiatedAt(null);
        adm.setDischargeCancelledReason(reason);
        admissionRepo.save(adm);

        audit(tid, admissionId, null, "DISCHARGE_CANCELLED", "ADMISSION", adm.getId(), null,
                "Discharge cancelled: " + Optional.ofNullable(reason).orElse("Clinician hold"));
        return Map.of("status", adm.getStatus().name(), "cancelled", true);
    }

    @Transactional
    public Map<String, Object> confirmDeparture(Long admissionId, Map<String, Object> req) {
        Long tid = requireTenantId();
        IpdAdmission adm = requireAdmission(admissionId, tid);
        if (adm.getStatus() == AdmissionStatus.DISCHARGED) {
            throw new IllegalStateException("Patient has already departed.");
        }

        boolean override = Boolean.TRUE.equals(req.get("overridePendingClearances"));
        if (override && !isAdmin()) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only Admin users can override pending department clearances.");
        }

        List<DischargeClearance> pending = ensureClearances(adm, tid).stream()
                .filter(c -> "PENDING".equals(c.getStatus()))
                .toList();
        if (!pending.isEmpty() && !override) {
            String depts = pending.stream().map(DischargeClearance::getDepartment).collect(Collectors.joining(", "));
            throw new IllegalStateException("Pending department clearances must be completed before departure: " + depts);
        }

        if (adm.getDischargeType() == null) {
            adm.setDischargeType(Optional.ofNullable(clean(req.get("dischargeType"))).orElse("NORMAL").toUpperCase(Locale.ROOT));
        }

        LocalDateTime now = LocalDateTime.now();
        adm.setStatus(AdmissionStatus.DISCHARGED);
        adm.setActualDischargeTime(now);
        adm.setDepartedAt(now);
        adm.setInvoiceGenerated(true);
        admissionRepo.save(adm);

        // Release current occupied bed ONLY upon confirmed departure
        allocationRepo.findByAdmissionIdAndIsCurrentTrueAndTenantId(admissionId, tid).ifPresent(alloc -> {
            alloc.setIsCurrent(false);
            alloc.setEndTime(now);
            allocationRepo.save(alloc);
            Bed b = alloc.getBed();
            b.setStatus(BedStatus.CLEANING);
            bedRepo.save(b);
        });

        // Also release any RESERVED bed previously held for this admission
        transferLogRepo.findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(admissionId, tid).stream()
                .filter(t -> Boolean.TRUE.equals(t.getPreviousBedReserved()) && "CONFIRMED".equals(t.getStatus()))
                .forEach(t -> {
                    Bed prev = t.getFromBed();
                    if (prev != null && prev.getStatus() == BedStatus.RESERVED) {
                        prev.setStatus(BedStatus.CLEANING);
                        bedRepo.save(prev);
                    }
                });

        audit(tid, admissionId, null, "PATIENT_DEPARTED_BED_RELEASED", "ADMISSION", adm.getId(), null,
                "Confirmed departure (" + adm.getDischargeType() + ")" + (override ? " [ADMIN OVERRIDE]" : ""));
        return Map.of("status", "DISCHARGED", "departedAt", now.toString(), "dischargeType", adm.getDischargeType());
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private List<DischargeClearance> ensureClearances(IpdAdmission adm, Long tid) {
        List<DischargeClearance> existing = clearanceRepo.findByAdmissionIdAndTenantIdOrderByDepartmentAsc(adm.getId(), tid);
        Set<String> present = existing.stream().map(DischargeClearance::getDepartment).collect(Collectors.toSet());
        List<DischargeClearance> result = new ArrayList<>(existing);
        for (String dept : CLEARANCE_DEPARTMENTS) {
            if (!present.contains(dept)) {
                DischargeClearance c = DischargeClearance.builder()
                        .admission(adm).department(dept).status("PENDING").pendingAmount(BigDecimal.ZERO).build();
                c.setTenantId(tid);
                result.add(clearanceRepo.save(c));
            }
        }
        result.sort(Comparator.comparing(DischargeClearance::getDepartment));
        return result;
    }

    private boolean isCoveredByPackage(IpdPackage pkg, BillingItemType type) {
        if (type == null) return false;
        String t = type.name();
        if (pkg.getExcludedTypes() != null && !pkg.getExcludedTypes().isBlank()) {
            boolean excluded = Arrays.stream(pkg.getExcludedTypes().split(","))
                    .map(s -> s.trim().toUpperCase(Locale.ROOT)).anyMatch(t::equals);
            if (excluded) return false;
        }
        if (pkg.getIncludedTypes() != null && !pkg.getIncludedTypes().isBlank()) {
            return Arrays.stream(pkg.getIncludedTypes().split(","))
                    .map(s -> s.trim().toUpperCase(Locale.ROOT)).anyMatch(t::equals);
        }
        return false;
    }

    private void recalculateBill(Billing bill) {
        BigDecimal gross = BigDecimal.ZERO;
        for (BillingItem i : bill.getItems()) {
            if (i.getItemType() == BillingItemType.DEPOSIT || i.getItemType() == BillingItemType.REFUND) continue;
            BigDecimal line = nz(i.getAmount()).multiply(BigDecimal.valueOf(i.getQuantity() != null ? i.getQuantity() : 1))
                    .subtract(nz(i.getDiscount()));
            gross = gross.add(line);
        }
        gross = gross.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        bill.setTotalAmount(gross);
        BigDecimal net = gross.subtract(nz(bill.getDiscount())).add(nz(bill.getTax())).max(BigDecimal.ZERO);
        bill.setNetAmount(net);
        updatePaymentStatus(bill);
    }

    private void updatePaymentStatus(Billing bill) {
        BigDecimal payable = nz(bill.getNetAmount()).subtract(nz(bill.getInsuranceAdjustment())).max(BigDecimal.ZERO);
        BigDecimal paid = nz(bill.getPaidAmount());
        if (payable.compareTo(BigDecimal.ZERO) > 0 && paid.compareTo(payable) >= 0) {
            bill.setPaymentStatus(PaymentStatus.PAID);
        } else if (paid.compareTo(BigDecimal.ZERO) > 0) {
            bill.setPaymentStatus(PaymentStatus.PARTIAL);
        } else {
            bill.setPaymentStatus(PaymentStatus.PENDING);
        }
    }

    private IpdAdmission requireAdmission(Long id, Long tid) {
        return admissionRepo.findByIdAndTenantId(id, tid)
                .orElseThrow(() -> new ResourceNotFoundException("IpdAdmission", "id", id));
    }

    private Billing requireBillForAdmission(Long admissionId, Long tid) {
        return billingRepo.findByIpdAdmissionIdAndTenantId(admissionId, tid)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "admissionId", admissionId));
    }

    private BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }

    private Map<String, Object> mapPolicy(IpdBillingPolicy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("chargingRule", p.getChargingRule());
        m.put("gracePeriodHours", p.getGracePeriodHours());
        m.put("checkoutCutoffHour", p.getCheckoutCutoffHour());
        m.put("chargeDayOneOnAdmission", p.getChargeDayOneOnAdmission());
        m.put("autoPostNursingCharge", p.getAutoPostNursingCharge());
        m.put("autoPostDietCharge", p.getAutoPostDietCharge());
        m.put("allowTempBedReservation", p.getAllowTempBedReservation());
        m.put("discountApprovalThresholdPct", p.getDiscountApprovalThresholdPct());
        m.put("updatedBy", p.getUpdatedBy());
        return m;
    }

    private Map<String, Object> mapPackage(IpdPackage p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("code", p.getCode());
        m.put("name", p.getName());
        m.put("description", p.getDescription());
        m.put("totalAmount", p.getTotalAmount());
        m.put("durationDays", p.getDurationDays());
        m.put("includedTypes", p.getIncludedTypes());
        m.put("excludedTypes", p.getExcludedTypes());
        m.put("roomTypeCovered", p.getRoomTypeCovered());
        m.put("active", p.getActive());
        return m;
    }

    private Map<String, Object> mapItem(BillingItem i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", i.getId());
        m.put("description", i.getDescription());
        m.put("amount", nz(i.getAmount()));
        m.put("quantity", i.getQuantity() != null ? i.getQuantity() : 1);
        m.put("discount", nz(i.getDiscount()));
        m.put("lineTotal", nz(i.getAmount()).multiply(BigDecimal.valueOf(i.getQuantity() != null ? i.getQuantity() : 1)).subtract(nz(i.getDiscount())));
        m.put("itemType", i.getItemType().name());
        m.put("sourceModule", i.getSourceModule() != null ? i.getSourceModule() : "MANUAL");
        m.put("sourceRefId", i.getSourceRefId());
        m.put("reversed", Boolean.TRUE.equals(i.getReversed()));
        m.put("reversalOfItemId", i.getReversalOfItemId());
        m.put("reversalReason", i.getReversalReason());
        m.put("reversedBy", i.getReversedBy());
        m.put("packageCovered", Boolean.TRUE.equals(i.getPackageCovered()));
        m.put("createdByName", i.getCreatedByName());
        m.put("createdAt", i.getCreatedAt() != null ? i.getCreatedAt().toString() : null);
        return m;
    }

    private Map<String, Object> mapAllocation(BedAllocation a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("bedId", a.getBed().getId());
        m.put("bedNumber", a.getBed().getBedNumber());
        m.put("roomNumber", a.getBed().getRoom().getRoomNumber());
        m.put("roomType", a.getBed().getRoom().getRoomType() != null ? a.getBed().getRoom().getRoomType().name() : "");
        m.put("wardName", a.getBed().getRoom().getWard().getName());
        m.put("dailyPriceAtTime", nz(a.getDailyPriceAtTime()));
        m.put("startTime", a.getStartTime() != null ? a.getStartTime().toString() : null);
        m.put("endTime", a.getEndTime() != null ? a.getEndTime().toString() : null);
        m.put("isCurrent", Boolean.TRUE.equals(a.getIsCurrent()));
        m.put("transferReason", a.getTransferReason());
        return m;
    }

    private Map<String, Object> mapTransfer(BedTransferLog t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("fromBedNumber", t.getFromBed().getBedNumber());
        m.put("fromWardName", t.getFromBed().getRoom().getWard().getName());
        m.put("toBedNumber", t.getToBed().getBedNumber());
        m.put("toWardName", t.getToBed().getRoom().getWard().getName());
        m.put("transferType", t.getTransferType());
        m.put("status", t.getStatus());
        m.put("fromDailyRate", nz(t.getFromDailyRate()));
        m.put("toDailyRate", nz(t.getToDailyRate()));
        m.put("differentialPosted", nz(t.getDifferentialPosted()));
        m.put("previousBedReserved", Boolean.TRUE.equals(t.getPreviousBedReserved()));
        m.put("reason", t.getReason());
        m.put("initiatedBy", t.getInitiatedBy());
        m.put("cancelledBy", t.getCancelledBy());
        m.put("cancelledReason", t.getCancelledReason());
        m.put("createdAt", t.getCreatedAt() != null ? t.getCreatedAt().toString() : null);
        return m;
    }

    private Map<String, Object> mapPayment(Payment p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("receiptNumber", p.getReceiptNumber());
        m.put("paymentType", p.getPaymentType() != null ? p.getPaymentType() : "PAYMENT");
        m.put("amount", nz(p.getAmount()));
        m.put("method", p.getMethod() != null ? p.getMethod().name() : "CASH");
        m.put("referenceNumber", p.getReferenceNumber());
        m.put("notes", p.getNotes());
        m.put("timestamp", p.getTimestamp() != null ? p.getTimestamp().toString() : null);
        return m;
    }

    private Map<String, Object> mapRefund(BillingRefund r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("refundNumber", r.getRefundNumber());
        m.put("amount", nz(r.getAmount()));
        m.put("method", r.getMethod() != null ? r.getMethod().name() : "CASH");
        m.put("referenceNumber", r.getReferenceNumber());
        m.put("reason", r.getReason());
        m.put("processedBy", r.getProcessedBy());
        m.put("createdAt", r.getCreatedAt() != null ? r.getCreatedAt().toString() : null);
        return m;
    }

    private Map<String, Object> mapClearance(DischargeClearance c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("department", c.getDepartment());
        m.put("status", c.getStatus());
        m.put("pendingAmount", nz(c.getPendingAmount()));
        m.put("remarks", c.getRemarks());
        m.put("clearedBy", c.getClearedBy());
        m.put("clearedAt", c.getClearedAt() != null ? c.getClearedAt().toString() : null);
        return m;
    }

    private Map<String, Object> mapAudit(IpdBillingAuditLog a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("admissionId", a.getAdmissionId());
        m.put("action", a.getAction());
        m.put("entityType", a.getEntityType());
        m.put("amount", a.getAmount());
        m.put("details", a.getDetails());
        m.put("actor", a.getActor());
        m.put("createdAt", a.getCreatedAt() != null ? a.getCreatedAt().toString() : null);
        return m;
    }
}
