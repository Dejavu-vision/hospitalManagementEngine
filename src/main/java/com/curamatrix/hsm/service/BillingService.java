package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.request.AddBillingItemRequest;
import com.curamatrix.hsm.dto.request.CollectPaymentRequest;
import com.curamatrix.hsm.dto.response.BillingItemResponse;
import com.curamatrix.hsm.dto.response.BillingResponse;
import com.curamatrix.hsm.dto.response.BillingSummaryResponse;
import com.curamatrix.hsm.dto.response.DiscountBreakdownDTO;
import com.curamatrix.hsm.dto.response.InsuranceSplitResponse;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.AdmissionStatus;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.PaymentMethod;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.BedAllocationRepository;
import com.curamatrix.hsm.repository.BillingItemRepository;
import com.curamatrix.hsm.repository.BillingRepository;
import com.curamatrix.hsm.repository.BillInsuranceSplitRepository;
import com.curamatrix.hsm.repository.DepartmentRepository;
import com.curamatrix.hsm.repository.HospitalServiceRepository;
import com.curamatrix.hsm.repository.InsurancePolicyRepository;
import com.curamatrix.hsm.repository.IpdAdmissionRepository;
import com.curamatrix.hsm.repository.PatientRegistrationRepository;
import com.curamatrix.hsm.repository.PatientRepository;
import com.curamatrix.hsm.repository.PaymentRepository;
import com.curamatrix.hsm.dto.response.PaymentRecordResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class BillingService {

    private final BillingRepository billingRepository;
    private final BillingItemRepository billingItemRepository;
    private final BillInsuranceSplitRepository splitRepository;
    private final HospitalServiceRepository hospitalServiceRepository;
    private final DepartmentRepository departmentRepository;
    private final PatientRegistrationRepository patientRegistrationRepository;
    private final InsurancePolicyRepository insurancePolicyRepository;
    private final PatientFinancialAccountService accountService;
    private final CatalogResolverService catalogResolver;
    private final PatientRepository patientRepository;
    private final BedAllocationRepository allocationRepository;
    private final IpdAdmissionRepository admissionRepository;
    private final PaymentRepository paymentRepository;

    // ─── Registration Validation ─────────────────────────────────────────────

    @Transactional(readOnly = true)
    public boolean isRegistrationValid(Long patientId, Long tenantId) {
        Optional<PatientRegistration> latest = patientRegistrationRepository.findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patientId, tenantId);
        return latest.isPresent() && !latest.get().isExpired();
    }

    // ─── Appointment Billing (existing flow — preserved) ─────────────────────

    @Transactional
    public Billing createAppointmentBilling(Appointment appointment, boolean payNow) {
        Patient patient = appointment.getPatient();
        Long tenantId = appointment.getTenantId();

        List<BillingItem> items = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        // Department context (used for catalog resolution of both fee types)
        Long departmentId = appointment.getDoctor().getDepartment() != null ? appointment.getDoctor().getDepartment().getId() : null;

        // 1. Check for Case Paper (Registration)
        if (!isRegistrationValid(patient.getId(), tenantId)) {
            HospitalService regService = catalogResolver.resolveRegistrationFee(departmentId, tenantId);
            BigDecimal regAmount = regService != null ? regService.getPrice() : BigDecimal.ZERO;

            if (regAmount.compareTo(BigDecimal.ZERO) > 0) {
                // Registration fee is ALWAYS patient-pay regardless of insurance
                BillingItem regItem = BillingItem.builder()
                        .description(regService.getServiceName() != null ? regService.getServiceName() : "Registration Fee")
                        .amount(regAmount)
                        .itemType(BillingItemType.REGISTRATION)
                        .quantity(1)
                        .insuranceCoverage(com.curamatrix.hsm.enums.InsuranceCoverage.NOT_COVERED)
                        .build();
                items.add(regItem);
                totalAmount = totalAmount.add(regAmount);
            }
        }

        // 2. Add Consultation Fee
        // Priority: Doctor's personal custom fee (when set > 0) >
        // Service Catalog rate (department-specific, then Hospital-wide) > ₹0
        Optional<HospitalService> consultOpt = catalogResolver.resolveConsultation(departmentId, tenantId);
        BigDecimal doctorOwnFee = appointment.getDoctor().getConsultationFee();

        BigDecimal fee;
        String desc;
        if (doctorOwnFee != null && doctorOwnFee.compareTo(BigDecimal.ZERO) > 0) {
            // Doctor has an explicit custom Personal Fee configured in Staff/Access Management
            fee = doctorOwnFee;
            desc = "Consultation - " + appointment.getDoctor().getUser().getFullName();
        } else if (consultOpt.isPresent()) {
            // No personal override — use department/hospital-wide Service Catalog rate
            fee = consultOpt.get().getPrice();
            desc = consultOpt.get().getServiceName();
        } else {
            // No personal fee and no catalog entry — charge ₹0
            fee = BigDecimal.ZERO;
            desc = "Consultation - " + appointment.getDoctor().getUser().getFullName();
        }

        BillingItem consultItem = BillingItem.builder()
                .description(desc)
                .amount(fee)
                .itemType(BillingItemType.CONSULTATION)
                .quantity(1)
                .insuranceCoverage(com.curamatrix.hsm.enums.InsuranceCoverage.NOT_COVERED)
                .build();
        items.add(consultItem);
        totalAmount = totalAmount.add(consultItem.getAmount());

        BigDecimal insuranceAdjustment = BigDecimal.ZERO;
        for (BillingItem item : items) {
            if (item.getInsuranceCoverage() == com.curamatrix.hsm.enums.InsuranceCoverage.COVERED) {
                insuranceAdjustment = insuranceAdjustment.add(item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity())));
            } else if (item.getInsuranceCoverage() == com.curamatrix.hsm.enums.InsuranceCoverage.PARTIAL) {
                insuranceAdjustment = insuranceAdjustment.add(item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity())).multiply(new BigDecimal("0.5")));
            }
        }

        BigDecimal netAmount = totalAmount.subtract(insuranceAdjustment);
        if (netAmount.compareTo(BigDecimal.ZERO) < 0) netAmount = BigDecimal.ZERO;

        Billing billing = Billing.builder()
                .appointment(appointment)
                .patient(patient)
                .invoiceNumber("INV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .totalAmount(totalAmount)
                .insuranceAdjustment(insuranceAdjustment)
                .netAmount(netAmount)
                .paymentStatus(payNow ? PaymentStatus.PAID : PaymentStatus.PENDING)
                .paidAmount(payNow ? totalAmount : BigDecimal.ZERO)
                .paidAt(payNow ? LocalDateTime.now() : null)
                .items(items)
                .build();

        billing.setTenantId(tenantId);
        items.forEach(item -> {
            item.setBilling(billing);
            if (payNow) {
                item.setPaymentStatus(PaymentStatus.PAID);
                item.setPaidAmount(item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity())));
            }
        });

        Billing savedBilling = billingRepository.save(billing);

        // 3. If registration was part of the bill, update patient registration
        boolean hasRegistration = items.stream().anyMatch(i -> i.getItemType() == BillingItemType.REGISTRATION);
        if (hasRegistration && payNow) {
            issueNewCasePaper(patient, savedBilling, tenantId);
        }

        accountService.recalculateAccountStatus(patient, tenantId);

        return savedBilling;
    }

    // ─── Registration Billing (existing flow — preserved) ────────────────────

    @Transactional
    public Billing createRegistrationBilling(Patient patient, Long tenantId, String paymentMethodStr) {
        // Validation removed as per request to allow re-registration even if valid paper exists
        
        // Resolve registration fee from Service Catalog (₹0 if not configured).
        // Honors: department-linked REGISTRATION service → legacy REG_FEE code →
        // any Hospital-wide REGISTRATION service added via the admin catalog.
        HospitalService regServiceResolved = catalogResolver.resolveRegistrationFee(null, tenantId);
        BigDecimal amount = regServiceResolved != null ? regServiceResolved.getPrice() : BigDecimal.ZERO;
        String description = regServiceResolved != null ? regServiceResolved.getServiceName() : "Registration Fee";
        BigDecimal insuranceAdjustment = BigDecimal.ZERO;

        BillingItem regItem = BillingItem.builder()
                .description(description)
                .amount(amount)
                .itemType(BillingItemType.REGISTRATION)
                .quantity(1)
                .insuranceCoverage(com.curamatrix.hsm.enums.InsuranceCoverage.NOT_COVERED)
                .build();

        PaymentMethod paymentMethod = parsePaymentMethod(paymentMethodStr);

        BigDecimal netAmount = amount.subtract(insuranceAdjustment);
        if (netAmount.compareTo(BigDecimal.ZERO) < 0) netAmount = BigDecimal.ZERO;

        Billing billing = Billing.builder()
                .patient(patient)
                .invoiceNumber("INV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .totalAmount(amount)
                .insuranceAdjustment(insuranceAdjustment)
                .netAmount(netAmount)
                .paymentStatus(PaymentStatus.PENDING) // Start as PENDING
                .paymentMethod(paymentMethod)
                .paidAmount(BigDecimal.ZERO)          // No payment yet
                .paidAt(null)
                .items(List.of(regItem))
                .build();

        billing.setTenantId(tenantId);
        regItem.setBilling(billing);

        Billing savedBilling = billingRepository.save(billing);
        accountService.recalculateAccountStatus(patient, tenantId);
        
        return savedBilling;
        // Note: issueNewCasePaper will be called in collectPayment() once status becomes PAID
    }

    /**
     * Issues a new case paper (PatientRegistration) for a patient.
     * Deactivates any existing active case papers first.
     * Exposed for ReceptionDeskService to call during explicit case paper creation.
     */
    public void issueNewCasePaperForPatient(Patient patient, Billing billing, Long tenantId) {
        issueNewCasePaper(patient, billing, tenantId);
    }

    private void issueNewCasePaper(Patient patient, Billing billing, Long tenantId) {
        int validityDays = 30;
        HospitalService regService = catalogResolver.resolveRegistrationFee(null, tenantId);
        if (regService != null && regService.getValidityPeriodDays() != null) {
            validityDays = regService.getValidityPeriodDays();
        }

        // Deactivate any existing active case papers for this patient
        patientRegistrationRepository
                .findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patient.getId(), tenantId)
                .ifPresent(existing -> {
                    existing.setActive(false);
                    patientRegistrationRepository.save(existing);
                });

        PatientRegistration registration = PatientRegistration.builder()
                .patient(patient)
                .billing(billing)
                .issuedAt(LocalDateTime.now())
                .expiresAt(LocalDateTime.now().plusDays(validityDays).toLocalDate().atTime(23, 59, 59))
                .active(true)
                .build();
        registration.setTenantId(tenantId);
        patientRegistrationRepository.save(registration);
    }

    // ─── NEW: Get Invoice by ID ──────────────────────────────────────────────

    @Transactional(readOnly = true)
    public BillingResponse getInvoiceById(Long id, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", id));
        return mapToResponse(billing);
    }

    // ─── NEW: Get All Invoices (filtered) ────────────────────────────────────

    @Transactional(readOnly = true)
    public List<BillingResponse> getAllInvoices(Long tenantId, String statusFilter) {
        List<Billing> billings;
        if (statusFilter != null && !statusFilter.equalsIgnoreCase("ALL")) {
            PaymentStatus status = PaymentStatus.valueOf(statusFilter.toUpperCase());
            billings = billingRepository.findAllByTenantIdAndPaymentStatusOrderByCreatedAtDesc(tenantId, status);
        } else {
            billings = billingRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId);
        }
        return billings.stream().map(this::mapToResponse).collect(Collectors.toList());
    }

    // ─── NEW: Get Patient Invoices ───────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<BillingResponse> getPatientInvoices(Long patientId, Long tenantId) {
        List<Billing> billings = billingRepository.findAllByPatientIdAndTenantId(patientId, tenantId);
        return billings.stream().map(this::mapToResponse).collect(Collectors.toList());
    }

    // ─── Create New Invoice for Patient ──────────────────────────────────────

    @Transactional
    public BillingResponse createPatientInvoice(Long patientId, Long tenantId) {
        Patient patient = patientRepository.findByIdAndTenantId(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));

        Billing billing = Billing.builder()
                .patient(patient)
                .invoiceNumber("INV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .totalAmount(BigDecimal.ZERO)
                .discount(BigDecimal.ZERO)
                .tax(BigDecimal.ZERO)
                .insuranceAdjustment(BigDecimal.ZERO)
                .netAmount(BigDecimal.ZERO)
                .paidAmount(BigDecimal.ZERO)
                .paymentStatus(PaymentStatus.PENDING)
                .items(new ArrayList<>())
                .build();
        billing.setTenantId(tenantId);

        Billing saved = billingRepository.save(billing);
        accountService.recalculateAccountStatus(patient, tenantId);
        log.info("Created new invoice {} for patient {}", saved.getInvoiceNumber(), patientId);
        return mapToResponse(saved);
    }

    // ─── NEW: Collect Payment ────────────────────────────────────────────────

    @Transactional
    public BillingResponse collectPayment(Long billingId, CollectPaymentRequest request, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantIdForUpdate(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.PAID) {
            throw new RuntimeException("Invoice is already fully paid");
        }
        if (billing.getPaymentStatus() == PaymentStatus.CANCELLED) {
            throw new RuntimeException("Cannot collect payment on a cancelled invoice");
        }

        PaymentMethod paymentMethod = parsePaymentMethod(request.getPaymentMethod());
        BigDecimal currentPaid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
        BigDecimal currentBalance = billing.getNetAmount().subtract(currentPaid);
        if (request.getAmount().compareTo(currentBalance) > 0) {
            throw new RuntimeException("Payment amount of ₹" + request.getAmount() + " exceeds the outstanding balance of ₹" + currentBalance);
        }

        BigDecimal newPaidAmount = currentPaid.add(request.getAmount());
        BigDecimal balance = billing.getNetAmount().subtract(newPaidAmount);

        billing.setPaymentMethod(paymentMethod);
        billing.setPaidAmount(newPaidAmount);
        billing.setRemarks(request.getRemarks());

        if (balance.compareTo(BigDecimal.ZERO) <= 0) {
            // Fully paid
            billing.setPaymentStatus(PaymentStatus.PAID);
            billing.setPaidAt(LocalDateTime.now());
            billing.setPaidAmount(billing.getNetAmount()); // cap at net
            
            // Mark all items as PAID
            billing.getItems().forEach(item -> {
                item.setPaymentStatus(PaymentStatus.PAID);
                item.setPaidAmount(item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity())));
            });

            // If registration was pending, activate case paper
            boolean hasRegistration = billing.getItems().stream()
                    .anyMatch(i -> i.getItemType() == BillingItemType.REGISTRATION);
            if (hasRegistration) {
                issueNewCasePaper(billing.getPatient(), billing, tenantId);
            }
        } else {
            if (newPaidAmount.compareTo(BigDecimal.ZERO) == 0) {
                billing.setPaymentStatus(PaymentStatus.PENDING);
            } else {
                billing.setPaymentStatus(PaymentStatus.PARTIAL);
            }
            
            // Allocate sequentially
            BigDecimal unallocatedPayment = request.getAmount();
            for (BillingItem item : billing.getItems()) {
                if (unallocatedPayment.compareTo(BigDecimal.ZERO) <= 0) break;
                if (item.getPaymentStatus() == PaymentStatus.PAID) continue;
                
                BigDecimal itemTotal = item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity()));
                BigDecimal itemBalance = itemTotal.subtract(item.getPaidAmount());
                
                if (itemBalance.compareTo(BigDecimal.ZERO) > 0) {
                    if (unallocatedPayment.compareTo(itemBalance) >= 0) {
                        item.setPaidAmount(item.getPaidAmount().add(itemBalance));
                        item.setPaymentStatus(PaymentStatus.PAID);
                        unallocatedPayment = unallocatedPayment.subtract(itemBalance);
                    } else {
                        item.setPaidAmount(item.getPaidAmount().add(unallocatedPayment));
                        item.setPaymentStatus(PaymentStatus.PARTIAL);
                        unallocatedPayment = BigDecimal.ZERO;
                    }
                }
            }
        }

        billing = billingRepository.save(billing);

        try {
            Payment payment = Payment.builder()
                    .patient(billing.getPatient())
                    .billing(billing)
                    .amount(request.getAmount())
                    .method(paymentMethod)
                    .referenceNumber(request.getRemarks())
                    .receiptNumber("REC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                    .build();
            payment.setTenantId(tenantId);
            paymentRepository.save(payment);
        } catch (Exception e) {
            log.error("Failed to persist payment record for billing {}: {}", billingId, e.getMessage());
        }

        log.info("Payment collected for billing {}: amount={}, method={}, status={}",
                billingId, request.getAmount(), paymentMethod, billing.getPaymentStatus());

        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);

        return mapToResponse(billing);
    }

    // ─── NEW: Apply Discount ─────────────────────────────────────────────────
    
    @Transactional
    public void cancelBilling(Long billingId, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.CANCELLED) {
            return;
        }

        if (billing.getPaidAmount() != null && billing.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            log.warn("Cannot cancel billing {} because payment of {} has already been collected", billingId, billing.getPaidAmount());
            throw new RuntimeException("Cannot cancel registration bill because payment of ₹" + billing.getPaidAmount() + " was already collected");
        }

        billing.setPaymentStatus(PaymentStatus.CANCELLED);
        billing.setRemarks((billing.getRemarks() != null ? billing.getRemarks() + "\n" : "") + "Cancelled due to case paper cancellation");
        billingRepository.save(billing);
        
        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);
        
        log.info("Billing {} cancelled", billingId);
    }

    @Transactional
    public BillingResponse cancelInvoice(Long billingId, String reason, Long tenantId) {
        return cancelInvoice(billingId, reason, "SYSTEM", tenantId);
    }

    @Transactional
    public BillingResponse cancelInvoice(Long billingId, String reason, String cancelledBy, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.CANCELLED) {
            return mapToResponse(billing);
        }

        if (billing.getIpdAdmission() != null || (billing.getInvoiceNumber() != null && billing.getInvoiceNumber().startsWith("IPD"))) {
            throw new RuntimeException("IPD admission invoices cannot be cancelled. Settle or discharge the admission instead.");
        }

        if (billing.getPaidAmount() != null && billing.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            throw new RuntimeException("Cannot cancel an invoice with payments already collected");
        }

        billing.setPaymentStatus(PaymentStatus.CANCELLED);
        String cancellationReason = (reason != null && !reason.isBlank()) ? reason : "Cancelled by user";
        String auditRemark = String.format("Cancelled by %s on %s. Reason: %s",
                (cancelledBy != null && !cancelledBy.isBlank()) ? cancelledBy : "SYSTEM",
                LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss")),
                cancellationReason);
        billing.setRemarks((billing.getRemarks() != null ? billing.getRemarks() + "\n" : "") + auditRemark);

        if (billing.getItems() != null) {
            billing.getItems().forEach(it -> it.setPaymentStatus(PaymentStatus.CANCELLED));
        }

        Billing saved = billingRepository.save(billing);
        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);
        log.info("Invoice {} cancelled by {}: {}", billingId, cancelledBy, cancellationReason);
        return mapToResponse(saved);
    }

    @Transactional
    public BillingResponse revertCancelInvoice(Long billingId, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() != PaymentStatus.CANCELLED) {
            return mapToResponse(billing);
        }

        BigDecimal net = billing.getNetAmount() != null ? billing.getNetAmount() : BigDecimal.ZERO;
        BigDecimal paid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
        BigDecimal balance = net.subtract(paid);

        if (balance.compareTo(BigDecimal.ZERO) <= 0 && net.compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(PaymentStatus.PAID);
        } else if (paid.compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(PaymentStatus.PARTIAL);
        } else {
            billing.setPaymentStatus(PaymentStatus.PENDING);
        }

        if (billing.getItems() != null) {
            billing.getItems().forEach(it -> {
                if (it.getPaidAmount() != null && it.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal itemTotal = it.getAmount().multiply(BigDecimal.valueOf(it.getQuantity()));
                    if (it.getPaidAmount().compareTo(itemTotal) >= 0) {
                        it.setPaymentStatus(PaymentStatus.PAID);
                    } else {
                        it.setPaymentStatus(PaymentStatus.PARTIAL);
                    }
                } else {
                    it.setPaymentStatus(PaymentStatus.PENDING);
                }
            });
        }

        billing.setRemarks((billing.getRemarks() != null ? billing.getRemarks() + "\n" : "") + "Cancellation reverted");
        Billing saved = billingRepository.save(billing);
        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);
        log.info("Invoice {} cancellation reverted", billingId);
        return mapToResponse(saved);
    }

    @Transactional
    public BillingResponse applyDiscount(Long billingId, BigDecimal discount, Long tenantId) {
        return applyDiscount(billingId, discount, tenantId, null);
    }

    @Transactional
    public BillingResponse applyDiscount(Long billingId, BigDecimal discount, Long tenantId, String appliedBy) {
        Billing billing = billingRepository.findByIdAndTenantIdForUpdate(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.PAID) {
            throw new RuntimeException("Cannot apply discount to a fully paid invoice");
        }

        if (discount != null && discount.compareTo(BigDecimal.ZERO) < 0) {
            throw new RuntimeException("Discount amount cannot be negative");
        }

        BigDecimal currentDiscount = billing.getDiscount() != null ? billing.getDiscount() : BigDecimal.ZERO;
        BigDecimal newDiscount = (discount == null || discount.compareTo(BigDecimal.ZERO) == 0) ? BigDecimal.ZERO : currentDiscount.add(discount);
        BigDecimal maxAllowedDiscount = (billing.getTotalAmount() != null ? billing.getTotalAmount() : BigDecimal.ZERO)
                .subtract(billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO);
        if (newDiscount.compareTo(maxAllowedDiscount) > 0) {
            throw new RuntimeException("Discount cannot reduce the bill below the already collected payment of ₹" + billing.getPaidAmount());
        }

        billing.setDiscount(newDiscount);

        // Track who applied the discount
        if (appliedBy != null && !appliedBy.isBlank()) {
            billing.setDiscountApprovedBy(appliedBy);
            billing.setDiscountApproved(true);
        }

        recalculateNetAmount(billing);
        billing = billingRepository.save(billing);

        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);

        log.info("Discount applied to billing {} by {}: discount={}, newNet={}", billingId, appliedBy, discount, billing.getNetAmount());
        return mapToResponse(billing);
    }

    // ─── NEW: Add Billing Item ───────────────────────────────────────────────

    @Transactional
    public BillingResponse addBillingItem(Long billingId, AddBillingItemRequest request, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.CANCELLED) {
            throw new RuntimeException("Cannot add items to a cancelled invoice");
        }

        BillingItemType itemType = BillingItemType.valueOf(request.getItemType().toUpperCase());
        int quantity = request.getQuantity() != null ? request.getQuantity() : 1;
        BigDecimal itemTotal = request.getAmount().multiply(BigDecimal.valueOf(quantity));

        BillingItem newItem = BillingItem.builder()
                .billing(billing)
                .description(request.getDescription())
                .amount(request.getAmount())
                .quantity(quantity)
                .itemType(itemType)
                .build();

        if (request.getDepartmentId() != null) {
            departmentRepository.findById(request.getDepartmentId())
                    .ifPresent(newItem::setDepartment);
        }

        if (request.getServiceCatalogItemId() != null) {
            hospitalServiceRepository.findById(request.getServiceCatalogItemId())
                    .ifPresent(newItem::setHospitalService);
        }

        boolean payNow = Boolean.TRUE.equals(request.getPayNow());
        if (payNow) {
            BigDecimal actualPaid = request.getPaidAmount() != null ? request.getPaidAmount() : itemTotal;
            newItem.setPaidAmount(actualPaid);
            if (actualPaid.compareTo(itemTotal) >= 0) {
                newItem.setPaymentStatus(PaymentStatus.PAID);
            } else if (actualPaid.compareTo(BigDecimal.ZERO) > 0) {
                newItem.setPaymentStatus(PaymentStatus.PARTIAL);
            } else {
                newItem.setPaymentStatus(PaymentStatus.PENDING);
            }
            BigDecimal currentPaid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
            billing.setPaidAmount(currentPaid.add(actualPaid));
            if (request.getPaymentMethod() != null) {
                try {
                    billing.setPaymentMethod(PaymentMethod.valueOf(request.getPaymentMethod().toUpperCase()));
                } catch (IllegalArgumentException e) {
                    billing.setPaymentMethod(PaymentMethod.CASH);
                }
            }
        } else {
            newItem.setPaymentStatus(PaymentStatus.PENDING);
            newItem.setPaidAmount(BigDecimal.ZERO);
        }

        if (billing.getItems() == null) {
            billing.setItems(new ArrayList<>());
        }
        billing.getItems().add(newItem);
        BigDecimal currentTotal = billing.getTotalAmount() != null ? billing.getTotalAmount() : BigDecimal.ZERO;
        billing.setTotalAmount(currentTotal.add(itemTotal));
        recalculateNetAmount(billing);

        if (payNow) {
            BigDecimal currentPaid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
            BigDecimal balance = billing.getNetAmount().subtract(currentPaid);
            if (balance.compareTo(BigDecimal.ZERO) <= 0) {
                billing.setPaymentStatus(PaymentStatus.PAID);
                billing.setPaidAt(LocalDateTime.now());
                billing.setPaidAmount(billing.getNetAmount());
            } else {
                billing.setPaymentStatus(PaymentStatus.PARTIAL);
            }
        }

        billing = billingRepository.save(billing);

        if (payNow) {
            boolean hasRegistration = newItem.getItemType() == BillingItemType.REGISTRATION;
            if (hasRegistration) {
                issueNewCasePaper(billing.getPatient(), billing, tenantId);
            }
        }

        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);

        log.info("Item added to billing {}: desc={}, amount={}, payNow={}", billingId, request.getDescription(), request.getAmount(), payNow);
        return mapToResponse(billing);
    }

    // ─── NEW: Update Billing Item Amount ─────────────────────────────────────

    @Transactional
    public BillingResponse updateBillingItemAmount(Long billingId, Long itemId, com.curamatrix.hsm.dto.request.UpdateBillingItemAmountRequest request, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.CANCELLED) {
            throw new RuntimeException("Cannot update item amount on a cancelled invoice");
        }

        if (billing.getPaymentStatus() == PaymentStatus.PAID) {
            throw new RuntimeException("Cannot update item amount on a paid invoice");
        }

        BillingItem item = billing.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("BillingItem", "id", itemId));

        BigDecimal newAmount = request.getAmount();
        BigDecimal itemPaid = item.getPaidAmount() != null ? item.getPaidAmount() : BigDecimal.ZERO;

        BigDecimal newTotal = newAmount.multiply(BigDecimal.valueOf(item.getQuantity()));
        if (newTotal.compareTo(itemPaid) < 0) {
            throw new RuntimeException("New amount cannot be less than already paid amount for this item");
        }

        // Subtract old total, add new total
        BigDecimal oldTotal = item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity()));
        billing.setTotalAmount(billing.getTotalAmount().subtract(oldTotal).add(newTotal));
        
        item.setAmount(newAmount);

        // Update item payment status if it was PAID but now costs more
        if (newTotal.compareTo(itemPaid) > 0 && itemPaid.compareTo(BigDecimal.ZERO) > 0) {
            item.setPaymentStatus(PaymentStatus.PARTIAL);
        } else if (newTotal.compareTo(itemPaid) == 0 && itemPaid.compareTo(BigDecimal.ZERO) > 0) {
            item.setPaymentStatus(PaymentStatus.PAID);
        }

        recalculateNetAmount(billing);

        // Update billing payment status
        BigDecimal balance = billing.getNetAmount().subtract(billing.getPaidAmount());
        if (balance.compareTo(BigDecimal.ZERO) <= 0) {
            billing.setPaymentStatus(PaymentStatus.PAID);
            billing.setPaidAt(LocalDateTime.now());
            billing.setPaidAmount(billing.getNetAmount());
        } else if (billing.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(PaymentStatus.PARTIAL);
        } else {
            billing.setPaymentStatus(PaymentStatus.PENDING);
        }

        billing = billingRepository.save(billing);
        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);

        log.info("Item {} amount updated on billing {}: new amount={}", itemId, billingId, newAmount);
        return mapToResponse(billing);
    }

    @Transactional
    public BillingResponse deleteBillingItem(Long billingId, Long itemId, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        if (billing.getPaymentStatus() == PaymentStatus.CANCELLED) {
            throw new RuntimeException("Cannot delete item on a cancelled invoice");
        }

        if (billing.getPaymentStatus() == PaymentStatus.PAID) {
            throw new RuntimeException("Cannot delete items from a paid invoice");
        }

        BillingItem item = billing.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("BillingItem", "id", itemId));

        if (item.getPaidAmount() != null && item.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            throw new RuntimeException("Cannot delete an item that already has payments recorded");
        }

        BigDecimal oldTotal = item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity()));
        BigDecimal currentTotal = billing.getTotalAmount() != null ? billing.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal newTotal = currentTotal.subtract(oldTotal);
        BigDecimal paid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
        if (newTotal.compareTo(paid) < 0) {
            throw new RuntimeException("Cannot delete item because collected payments exceed the remaining bill total");
        }

        billing.getItems().remove(item);
        billingItemRepository.delete(item);

        billing.setTotalAmount(newTotal.max(BigDecimal.ZERO));

        recalculateNetAmount(billing);

        BigDecimal balance = billing.getNetAmount().subtract(billing.getPaidAmount());
        if (balance.compareTo(BigDecimal.ZERO) <= 0 && billing.getNetAmount().compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(PaymentStatus.PAID);
            billing.setPaidAt(LocalDateTime.now());
        } else if (billing.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(PaymentStatus.PARTIAL);
        } else {
            billing.setPaymentStatus(PaymentStatus.PENDING);
        }

        billing = billingRepository.save(billing);
        accountService.recalculateAccountStatus(billing.getPatient(), tenantId);

        log.info("Item {} removed from billing {}", itemId, billingId);
        return mapToResponse(billing);
    }

    // ─── NEW: Dashboard Summary ──────────────────────────────────────────────

    @Transactional(readOnly = true)
    public BillingSummaryResponse getDashboardSummary(Long tenantId) {
        long totalInvoices = billingRepository.countByTenantId(tenantId);
        long pendingCount = billingRepository.countByTenantIdAndPaymentStatus(tenantId, PaymentStatus.PENDING);
        long paidCount = billingRepository.countByTenantIdAndPaymentStatus(tenantId, PaymentStatus.PAID);
        long partialCount = billingRepository.countByTenantIdAndPaymentStatus(tenantId, PaymentStatus.PARTIAL);
        long cancelledCount = billingRepository.countByTenantIdAndPaymentStatus(tenantId, PaymentStatus.CANCELLED);

        BigDecimal totalRevenue = billingRepository.sumTotalPaidRevenueByTenantId(tenantId);
        BigDecimal pendingAmount = billingRepository.sumPendingBalanceByTenantId(tenantId);

        LocalDate today = LocalDate.now();
        LocalDateTime startOfDay = today.atStartOfDay();
        LocalDateTime endOfDay = today.atTime(LocalTime.MAX);
        BigDecimal collectedToday = billingRepository.sumPaidAmountToday(tenantId, startOfDay, endOfDay);

        return BillingSummaryResponse.builder()
                .totalInvoices(totalInvoices)
                .pendingCount(pendingCount)
                .paidCount(paidCount)
                .partialCount(partialCount)
                .cancelledCount(cancelledCount)
                .totalRevenue(totalRevenue)
                .pendingAmount(pendingAmount)
                .collectedToday(collectedToday)
                .build();
    }

    // ─── Phase 3: Calculate Insurance Split ─────────────────────────────────

    /**
     * Called by billing controller when TPA has approved a pre-auth.
     * Calculates exact patient liability from policy limits.
     */
    @Transactional
    public BillingResponse calculateInsuranceSplit(Long billingId, Long policyId, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantId(billingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Billing", "id", billingId));

        InsurancePolicy policy = insurancePolicyRepository.findByIdAndTenantId(policyId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("InsurancePolicy", "id", policyId));

        BigDecimal gross = billing.getTotalAmount();
        BigDecimal nonPayable = BigDecimal.ZERO;
        BigDecimal roomRentDeductible = BigDecimal.ZERO;

        // Step 1: Separate non-payable items
        for (BillingItem item : billing.getItems()) {
            boolean itemPayable = item.getInsuranceCoverage() != com.curamatrix.hsm.enums.InsuranceCoverage.NOT_COVERED;
            if (!itemPayable) {
                nonPayable = nonPayable.add(item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity())));
            }
        }

        // Step 2: Room rent proportionality — future enhancement can pull actual room rent from admission
        // For now, if roomRentLimit is set and > 0, we apply a placeholder calculation
        // (Full implementation needs actual room rent from bed/ward)
        // roomRentDeductible remains 0 for OPD; IPD will enhance this in Phase 4

        // Step 3: Covered base
        BigDecimal coveredBase = gross.subtract(nonPayable).subtract(roomRentDeductible);
        if (coveredBase.compareTo(BigDecimal.ZERO) < 0) coveredBase = BigDecimal.ZERO;

        // Step 4: Co-pay
        BigDecimal copayPct = policy.getCopayPct() != null ? policy.getCopayPct() : BigDecimal.ZERO;
        BigDecimal copayAmount = coveredBase.multiply(copayPct).divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP);

        // Step 5: Patient liability and insurance claim
        BigDecimal patientLiability = nonPayable.add(roomRentDeductible).add(copayAmount);
        if (patientLiability.compareTo(BigDecimal.ZERO) < 0) patientLiability = BigDecimal.ZERO;
        BigDecimal insuranceClaim = gross.subtract(patientLiability);
        if (insuranceClaim.compareTo(BigDecimal.ZERO) < 0) insuranceClaim = BigDecimal.ZERO;

        // Persist split
        BillInsuranceSplit split = splitRepository.findByBillingId(billingId)
                .orElse(BillInsuranceSplit.builder().billing(billing).build());
        split.setInsurancePolicy(policy);
        split.setGrossAmount(gross);
        split.setNonPayableAmount(nonPayable);
        split.setRoomRentDeductible(roomRentDeductible);
        split.setCoveredBase(coveredBase);
        split.setCopayAmount(copayAmount);
        split.setPatientLiability(patientLiability);
        split.setInsuranceClaim(insuranceClaim);
        split.setTenantId(tenantId);
        splitRepository.save(split);

        // Update billing net amount to patient liability
        billing.setInsuranceAdjustment(insuranceClaim);
        billing.setNetAmount(patientLiability);
        billingRepository.save(billing);

        log.info("Insurance split calculated for billing {}: patient=₹{}, insurance=₹{}", billingId, patientLiability, insuranceClaim);
        return mapToResponse(billing);
    }

    // ─── Legacy markAsPaid (preserved for backward compat) ───────────────────

    @Transactional
    public void markAsPaid(Long billingId, Long tenantId) {
        Billing billing = billingRepository.findByIdAndTenantIdForUpdate(billingId, tenantId)
                .orElseThrow(() -> new RuntimeException("Billing not found"));

        if (billing.getPaymentStatus() != PaymentStatus.PAID) {
            billing.setPaymentStatus(PaymentStatus.PAID);
            billing.setPaidAmount(billing.getNetAmount());
            billing.setPaidAt(LocalDateTime.now());
            
            billing.getItems().forEach(item -> {
                item.setPaymentStatus(PaymentStatus.PAID);
                item.setPaidAmount(item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity())));
            });
            
            billingRepository.save(billing);

            boolean hasRegistration = billing.getItems().stream()
                    .anyMatch(i -> i.getItemType() == BillingItemType.REGISTRATION);
            if (hasRegistration) {
                issueNewCasePaper(billing.getPatient(), billing, tenantId);
            }
        }
    }

    // ─── Helper: Recalculate Net Amount ──────────────────────────────────────

    private void recalculateNetAmount(Billing billing) {
        BigDecimal net = billing.getTotalAmount()
                .subtract(billing.getDiscount() != null ? billing.getDiscount() : BigDecimal.ZERO)
                .subtract(billing.getInsuranceAdjustment() != null ? billing.getInsuranceAdjustment() : BigDecimal.ZERO)
                .add(billing.getTax() != null ? billing.getTax() : BigDecimal.ZERO);
        if (net.compareTo(BigDecimal.ZERO) < 0) {
            net = BigDecimal.ZERO;
        }
        billing.setNetAmount(net);

        BigDecimal balance = billing.getNetAmount().subtract(billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO);
        if (balance.compareTo(BigDecimal.ZERO) <= 0) {
            billing.setPaymentStatus(PaymentStatus.PAID);
            if (billing.getPaidAt() == null) {
                billing.setPaidAt(LocalDateTime.now());
            }
            billing.setPaidAmount(billing.getNetAmount());
            if (billing.getItems() != null) {
                billing.getItems().forEach(item -> {
                    item.setPaymentStatus(PaymentStatus.PAID);
                    BigDecimal itemTotal = item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity()));
                    item.setPaidAmount(itemTotal);
                });
            }
        } else if (billing.getPaidAmount() != null && billing.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            billing.setPaymentStatus(PaymentStatus.PARTIAL);
            billing.setPaidAt(null);
        } else {
            billing.setPaymentStatus(PaymentStatus.PENDING);
            billing.setPaidAt(null);
        }
    }

    // ─── DTO Mapping ─────────────────────────────────────────────────────────

    public BillingResponse mapToResponse(Billing billing) {
        BigDecimal net = billing.getNetAmount() != null ? billing.getNetAmount() : BigDecimal.ZERO;
        BigDecimal paid = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
        BigDecimal balance = net.subtract(paid);
        if (balance.compareTo(BigDecimal.ZERO) < 0) balance = BigDecimal.ZERO;

        List<BillingItemResponse> itemResponses = billing.getItems() != null
                ? billing.getItems().stream()
                    .map(this::mapItemToResponse)
                    .collect(Collectors.toList())
                : new ArrayList<>();

        Patient patient = billing.getPatient();

        // Parse discount breakdown from sectionDiscounts
        List<DiscountBreakdownDTO> discountBreakdown = new java.util.ArrayList<>();
        try {
            java.util.Map<String, BigDecimal> sectionDiscountsMap = billing.getSectionDiscountsMap();
            BigDecimal sumOfDepartmentDiscounts = BigDecimal.ZERO;
            
            for (java.util.Map.Entry<String, BigDecimal> entry : sectionDiscountsMap.entrySet()) {
                BigDecimal amount = entry.getValue();
                if (amount == null) {
                    amount = BigDecimal.ZERO; // Handle null amounts
                }
                // Only include non-zero discount amounts
                if (amount.compareTo(BigDecimal.ZERO) > 0) {
                    discountBreakdown.add(DiscountBreakdownDTO.builder()
                            .departmentName(entry.getKey())
                            .discountAmount(amount)
                            .build());
                    sumOfDepartmentDiscounts = sumOfDepartmentDiscounts.add(amount);
                }
            }
            
            // Validate sum of department discounts against aggregate discount
            if (!discountBreakdown.isEmpty() && billing.getDiscount() != null) {
                BigDecimal difference = sumOfDepartmentDiscounts.subtract(billing.getDiscount()).abs();
                if (difference.compareTo(new BigDecimal("0.01")) > 0) {
                    log.warn("Discount mismatch for billing {}: sum of department discounts (₹{}) != aggregate discount (₹{})",
                            billing.getId(), sumOfDepartmentDiscounts, billing.getDiscount());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse section discounts for billing {}: {}", billing.getId(), e.getMessage());
            // Continue with empty breakdown - graceful error handling
        }

        BillingResponse resp = BillingResponse.builder()
                .id(billing.getId())
                .invoiceNumber(billing.getInvoiceNumber())
                .patientId(patient.getId())
                .patientName(patient.getFirstName() + " " + patient.getLastName())
                .patientCode(patient.getPatientCode())
                .appointmentId(billing.getAppointment() != null ? billing.getAppointment().getId() : null)
                .totalAmount(billing.getTotalAmount())
                .discount(billing.getDiscount())
                .tax(billing.getTax())
                .insuranceAdjustment(billing.getInsuranceAdjustment())
                .netAmount(billing.getNetAmount())
                .paidAmount(billing.getPaidAmount())
                .balanceAmount(balance)
                .paymentStatus(billing.getPaymentStatus().name())
                .paymentMethod(billing.getPaymentMethod() != null ? billing.getPaymentMethod().name() : null)
                .items(itemResponses)
                .createdAt(billing.getCreatedAt())
                .paidAt(billing.getPaidAt())
                .createdByName(billing.getCreatedBy() != null ? billing.getCreatedBy().getFullName() : null)
                .remarks(billing.getRemarks())
                .discountBreakdown(discountBreakdown)
                .discountApproved(billing.getDiscountApproved())
                .discountApprovedBy(billing.getDiscountApprovedBy())
                .discountFeedback(billing.getDiscountFeedback())
                .build();

        // Attach IPD Admission details if present
        IpdAdmission admission = billing.getIpdAdmission();
        if (admission == null && patient != null) {
            List<IpdAdmission> admissions = admissionRepository.findByPatientIdAndTenantId(patient.getId(), billing.getTenantId());
            admission = admissions.stream()
                    .filter(a -> a.getStatus() == AdmissionStatus.ADMITTED)
                    .findFirst()
                    .orElse(null);
        }
        if (admission != null) {
            resp.setIpdAdmissionId(admission.getId());
            resp.setAdmissionNumber(admission.getAdmissionNumber());
            resp.setAdmissionStatus(admission.getStatus() != null ? admission.getStatus().name() : null);

            Optional<BedAllocation> alloc = allocationRepository.findByAdmissionIdAndIsCurrentTrueAndTenantId(admission.getId(), billing.getTenantId());
            if (alloc.isPresent() && alloc.get().getBed() != null) {
                Bed bed = alloc.get().getBed();
                resp.setBedNumber(bed.getBedNumber());
                if (bed.getRoom() != null && bed.getRoom().getWard() != null) {
                    resp.setWardName(bed.getRoom().getWard().getName());
                }
            }
        }

        // Attach insurance split if present
        splitRepository.findByBillingId(billing.getId()).ifPresent(split -> {
            resp.setInsuranceSplit(InsuranceSplitResponse.builder()
                    .splitId(split.getId())
                    .insurancePolicyId(split.getInsurancePolicy() != null ? split.getInsurancePolicy().getId() : null)
                    .insurerName(split.getInsurancePolicy() != null && split.getInsurancePolicy().getPayer() != null ? split.getInsurancePolicy().getPayer().getInsurerName() : null)
                    .policyNumber(split.getInsurancePolicy() != null ? split.getInsurancePolicy().getPolicyNumber() : null)
                    .grossAmount(split.getGrossAmount())
                    .nonPayableAmount(split.getNonPayableAmount())
                    .roomRentDeductible(split.getRoomRentDeductible())
                    .coveredBase(split.getCoveredBase())
                    .copayAmount(split.getCopayAmount())
                    .patientLiability(split.getPatientLiability())
                    .insuranceClaim(split.getInsuranceClaim())
                    .calculatedAt(split.getCalculatedAt())
                    .build());
        });

        // Attach payment records for receipt and audit history
        List<PaymentRecordResponse> paymentRecords = new ArrayList<>();
        if (billing.getId() != null) {
            try {
                List<Payment> payments = paymentRepository.findAllByBillingIdAndTenantIdOrderByTimestampDesc(billing.getId(), billing.getTenantId());
                if (payments != null && !payments.isEmpty()) {
                    paymentRecords = payments.stream().map(p -> PaymentRecordResponse.builder()
                            .id(p.getId())
                            .receiptNumber(p.getReceiptNumber() != null ? p.getReceiptNumber() : "REC-" + p.getId())
                            .amount(p.getAmount())
                            .paymentMethod(p.getMethod() != null ? p.getMethod().name() : (billing.getPaymentMethod() != null ? billing.getPaymentMethod().name() : "CASH"))
                            .referenceNumber(p.getReferenceNumber())
                            .paymentDate(p.getTimestamp() != null ? p.getTimestamp() : billing.getPaidAt())
                            .build()).collect(Collectors.toList());
                }
            } catch (Exception e) {
                log.warn("Could not load payment records for billing {}: {}", billing.getId(), e.getMessage());
            }
        }
        if (paymentRecords.isEmpty() && billing.getPaidAmount() != null && billing.getPaidAmount().compareTo(BigDecimal.ZERO) > 0) {
            paymentRecords.add(PaymentRecordResponse.builder()
                    .id(billing.getId())
                    .receiptNumber("REC-" + (billing.getInvoiceNumber() != null ? billing.getInvoiceNumber().replace("INV-", "").replace("IPD-", "").replace("OPD-", "") : billing.getId()))
                    .amount(billing.getPaidAmount())
                    .paymentMethod(billing.getPaymentMethod() != null ? billing.getPaymentMethod().name() : "CASH")
                    .referenceNumber(billing.getRemarks())
                    .paymentDate(billing.getPaidAt() != null ? billing.getPaidAt() : billing.getCreatedAt())
                    .build());
        }
        resp.setPaymentRecords(paymentRecords);

        return resp;
    }

    private BillingItemResponse mapItemToResponse(BillingItem item) {
        BigDecimal subtotal = item.getAmount().multiply(BigDecimal.valueOf(item.getQuantity()));
        return BillingItemResponse.builder()
                .id(item.getId())
                .description(item.getDescription())
                .amount(item.getAmount())
                .quantity(item.getQuantity())
                .itemType(item.getItemType().name())
                .insuranceCoverage(item.getInsuranceCoverage() != null ? item.getInsuranceCoverage().name() : null)
                .subtotal(subtotal)
                .paymentStatus(item.getPaymentStatus() != null ? item.getPaymentStatus().name() : "PENDING")
                .paidAmount(item.getPaidAmount())
                .departmentId(item.getDepartment() != null ? item.getDepartment().getId() : null)
                .departmentName(item.getDepartment() != null ? item.getDepartment().getName() : null)
                .serviceCatalogItemId(item.getHospitalService() != null ? item.getHospitalService().getId() : null)
                .createdAt(item.getCreatedAt())
                .build();
    }

    private PaymentMethod parsePaymentMethod(String method) {
        if (method == null || method.isBlank()) return PaymentMethod.CASH;
        try {
            return PaymentMethod.valueOf(method.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            if ("NET_BANKING".equalsIgnoreCase(method) || "NETBANKING".equalsIgnoreCase(method)) {
                return PaymentMethod.NETBANKING;
            }
            return PaymentMethod.CASH;
        }
    }
}
