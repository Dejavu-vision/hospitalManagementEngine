package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.lab.TemplateVersionDto;
import com.curamatrix.hsm.dto.request.LabPrescriptionItemRequest;
import com.curamatrix.hsm.dto.request.LabPrescriptionRequest;
import com.curamatrix.hsm.dto.request.ReceptionistLabRegistrationRequest;
import com.curamatrix.hsm.dto.response.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class LabPrescriptionService {

    private final LabPrescriptionRepository labPrescriptionRepository;
    private final LabServiceRepository labServiceRepository;
    private final LabTestRepository labTestRepository;
    private final LabServiceService labServiceService;
    private final BillingRepository billingRepository;
    private final PatientRepository patientRepository;
    private final DoctorRepository doctorRepository;
    private final AppointmentRepository appointmentRepository;
    private final DiagnosisRepository diagnosisRepository;
    private final UserRepository userRepository;
    private final HospitalInvestigationRepository hospitalInvestigationRepository;
    private final InvestigationTemplateRepository investigationTemplateRepository;
    private final InvestigationTemplateService investigationTemplateService;
    private final ExternalLabPartnerRepository externalLabPartnerRepository;
    private final ExternalLabTestMappingRepository externalLabTestMappingRepository;
    private final IpdAdmissionRepository ipdAdmissionRepository;
    private final BillingItemRepository billingItemRepository;
    private final LabAuditService labAuditService;
    private final ObjectMapper objectMapper;

    // ==================== 7.1: Doctor Digital Prescription Workflow ====================

    @Transactional
    public LabPrescriptionResponse createDoctorPrescription(LabPrescriptionRequest request) {
        Long tenantId = TenantContext.getTenantId();
        User currentUser = getAuthenticatedUser();

        // Require either OPD appointmentId or IPD ipdAdmissionId for strict encounter isolation
        if (request.getAppointmentId() == null && request.getIpdAdmissionId() == null) {
            throw new IllegalArgumentException("Either appointmentId (OPD encounter) or ipdAdmissionId (IPD admission) is required for lab orders.");
        }

        // Look up patient
        Patient patient = patientRepository.findByIdAndTenantId(request.getPatientId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", request.getPatientId()));

        // Look up appointment (if OPD)
        Appointment appointment = null;
        if (request.getAppointmentId() != null) {
            appointment = appointmentRepository.findById(request.getAppointmentId())
                    .filter(a -> a.getTenantId().equals(tenantId))
                    .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", request.getAppointmentId()));
        }

        // Look up IPD admission (if IPD)
        IpdAdmission ipdAdmission = null;
        if (request.getIpdAdmissionId() != null) {
            ipdAdmission = ipdAdmissionRepository.findByIdAndTenantId(request.getIpdAdmissionId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("IpdAdmission", "id", request.getIpdAdmissionId()));
        }

        // Look up doctor from authenticated user (or from encounter when admin places supplementary order)
        Doctor doctor = doctorRepository.findByUserId(currentUser.getId()).orElse(null);
        if (doctor == null && appointment != null) {
            doctor = appointment.getDoctor();
        } else if (doctor == null && ipdAdmission != null) {
            doctor = ipdAdmission.getPrimaryDoctor();
        }
        if (doctor == null) {
            throw new ResourceNotFoundException("Doctor", "userId", currentUser.getId());
        }

        // Resolve consultation (Diagnosis) ID for full traceability
        Long consultationId = request.getConsultationId();
        if (consultationId == null && appointment != null) {
            consultationId = diagnosisRepository.findByAppointmentIdAndTenantId(appointment.getId(), tenantId)
                    .map(Diagnosis::getId).orElse(null);
        }

        boolean isSupplementary = Boolean.TRUE.equals(request.getSupplementary());
        if (isSupplementary && (request.getSupplementaryReason() == null || request.getSupplementaryReason().isBlank())) {
            throw new IllegalArgumentException("A reason is required for supplementary investigation orders.");
        }

        // Validate all lab services are active and resolve prices
        List<LabService> labServices = validateAndFetchLabServices(request.getItems(), tenantId);

        // Prevent duplicate active orders in the SAME encounter/admission
        List<LabPrescription> scopedExisting = (ipdAdmission != null)
                ? labPrescriptionRepository.findByPatientIdAndIpdAdmissionIdAndTenantIdOrderByCreatedAtDesc(patient.getId(), ipdAdmission.getId(), tenantId)
                : labPrescriptionRepository.findByPatientIdAndAppointmentIdAndTenantIdOrderByCreatedAtDesc(patient.getId(), appointment.getId(), tenantId);
        java.util.Set<Long> existingActiveServiceIds = new java.util.HashSet<>();
        for (LabPrescription ep : scopedExisting) {
            if (ep.getLabTests() == null) continue;
            for (LabTest et : ep.getLabTests()) {
                if (et.getStatus() != com.curamatrix.hsm.enums.TestStatus.CANCELLED && et.getLabService() != null) {
                    existingActiveServiceIds.add(et.getLabService().getId());
                }
            }
        }
        java.util.Set<Long> requestSeenIds = new java.util.HashSet<>();
        for (LabService ls : labServices) {
            if (!requestSeenIds.add(ls.getId())) {
                throw new IllegalArgumentException("Duplicate test '" + ls.getServiceName() + "' in the same order request.");
            }
            if (existingActiveServiceIds.contains(ls.getId())) {
                throw new com.curamatrix.hsm.exception.DuplicateResourceException(
                        "LabTest", "service", ls.getServiceName() + " is already ordered for this encounter/admission.");
            }
        }

        // Create LabPrescription
        LabPrescription prescription = LabPrescription.builder()
                .patient(patient)
                .doctor(doctor)
                .appointment(appointment)
                .ipdAdmission(ipdAdmission)
                .consultationId(consultationId)
                .supplementary(isSupplementary)
                .supplementaryReason(request.getSupplementaryReason() != null ? request.getSupplementaryReason().trim() : null)
                .createdBy(currentUser)
                .build();
        prescription.setTenantId(tenantId);

        // Create LabTests
        List<LabTest> labTests = createLabTests(request.getItems(), labServices, prescription, tenantId);
        prescription.setLabTests(labTests);

        LabPrescription savedPrescription = labPrescriptionRepository.save(prescription);

        // Only create/update a bill if at least one hospital-billed non-package test exists
        boolean hasBillableTest = labTests.stream().anyMatch(this::isPatientBillable);
        Billing savedBilling = null;
        if (hasBillableTest) {
            Optional<Billing> ipdBill = ipdAdmission != null
                    ? billingRepository.findByIpdAdmissionIdAndTenantId(ipdAdmission.getId(), tenantId)
                    : findActiveIpdBilling(patient.getId(), tenantId);
            final Appointment apptFinal = appointment;
            Billing billing = ipdBill.orElseGet(() -> findOrCreateBillingForAppointment(apptFinal, patient, tenantId));
            String ctx = ipdBill.isPresent() ? "IPD" : "OPD";
            labTests.forEach(t -> t.setBillingContext(isPatientBillable(t) ? ctx : "DIRECT_EXTERNAL"));
            createBillingItems(labTests, labServices, billing);
            savedBilling = billingRepository.save(billing);
            linkBillingItemIds(labTests, savedBilling);
        } else {
            labTests.forEach(t -> t.setBillingContext(Boolean.TRUE.equals(t.getPackageCovered()) ? "PACKAGE_INCLUDED" : "DIRECT_EXTERNAL"));
            labTestRepository.saveAll(labTests);
        }
        auditCreatedTests(savedPrescription, labTests, tenantId);
        if (isSupplementary) {
            labAuditService.record(tenantId, "LAB_PRESCRIPTION", savedPrescription.getId(), "SUPPLEMENTARY_ORDER",
                    "Supplementary lab order (" + labTests.size() + " tests): " + prescription.getSupplementaryReason(),
                    null, java.util.Map.of("patientId", patient.getId(), "doctorId", doctor.getId(),
                            "appointmentId", appointment != null ? appointment.getId() : 0L,
                            "ipdAdmissionId", ipdAdmission != null ? ipdAdmission.getId() : 0L));
        }

        log.info("Doctor prescription created: id={}, patientId={}, appointmentId={}, ipdAdmissionId={}, tests={}",
                savedPrescription.getId(), patient.getId(),
                appointment != null ? appointment.getId() : null,
                ipdAdmission != null ? ipdAdmission.getId() : null,
                labTests.size());

        LabPrescriptionResponse response = mapToResponse(savedPrescription);
        if (savedBilling != null) {
            response.setBillingId(savedBilling.getId());
            response.setInvoiceNumber(savedBilling.getInvoiceNumber());
            response.setTotalAmount(savedBilling.getTotalAmount());
        }
        return response;
    }

    // ==================== 7.2: Receptionist Lab Registration Workflow ====================

    @Transactional
    public LabPrescriptionResponse createReceptionistRegistration(ReceptionistLabRegistrationRequest request) {
        Long tenantId = TenantContext.getTenantId();
        User currentUser = getAuthenticatedUser();

        // Look up patient
        Patient patient = patientRepository.findByIdAndTenantId(request.getPatientId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", request.getPatientId()));

        // Validate supplementary audit fields when receptionist adds a written / missed test
        boolean isSupplementary = Boolean.TRUE.equals(request.getSupplementary());
        String suppReason = request.getSupplementaryReason() != null ? request.getSupplementaryReason().trim() : null;
        if (isSupplementary && (suppReason == null || suppReason.isEmpty())) {
            throw new IllegalArgumentException("A reason is required for supplementary investigation orders.");
        }

        Doctor orderingDoctor = null;
        if (request.getDoctorId() != null && request.getDoctorId() > 0) {
            orderingDoctor = doctorRepository.findById(request.getDoctorId())
                    .filter(d -> d.getUser() != null && tenantId.equals(d.getUser().getTenantId()))
                    .orElseThrow(() -> new ResourceNotFoundException("Doctor", "id", request.getDoctorId()));
        }

        Appointment linkedAppointment = null;
        if (request.getAppointmentId() != null && request.getAppointmentId() > 0) {
            linkedAppointment = appointmentRepository.findByIdAndTenantId(request.getAppointmentId(), tenantId)
                    .orElse(null);
            if (orderingDoctor == null && linkedAppointment != null) {
                orderingDoctor = linkedAppointment.getDoctor();
            }
        }

        // Validate all lab services are active and resolve prices
        List<LabService> labServices = validateAndFetchLabServices(request.getItems(), tenantId);

        // Create LabPrescription (preserves ordering doctor, encounter & supplementary audit trail)
        LabPrescription prescription = LabPrescription.builder()
                .patient(patient)
                .doctor(orderingDoctor)
                .appointment(linkedAppointment)
                .supplementary(isSupplementary)
                .supplementaryReason(suppReason)
                .createdBy(currentUser)
                .build();
        prescription.setTenantId(tenantId);

        // Create LabTests
        List<LabTest> labTests = createLabTests(request.getItems(), labServices, prescription, tenantId);
        prescription.setLabTests(labTests);

        LabPrescription savedPrescription = labPrescriptionRepository.save(prescription);

        // Create/update bill only when at least one hospital-billed non-package test is present
        boolean hasBillableTest = labTests.stream().anyMatch(this::isPatientBillable);
        Billing savedBilling = null;
        if (hasBillableTest) {
            Optional<Billing> ipdBill = findActiveIpdBilling(patient.getId(), tenantId);
            Billing billing = ipdBill.orElseGet(() -> createDedicatedBillingForLabOrder(patient, tenantId));
            String ctx = ipdBill.isPresent() ? "IPD" : "WALK_IN";
            labTests.forEach(t -> t.setBillingContext(isPatientBillable(t) ? ctx : "DIRECT_EXTERNAL"));
            createBillingItems(labTests, labServices, billing);
            savedBilling = billingRepository.save(billing);
            linkBillingItemIds(labTests, savedBilling);
        } else {
            labTests.forEach(t -> t.setBillingContext(Boolean.TRUE.equals(t.getPackageCovered()) ? "PACKAGE_INCLUDED" : "DIRECT_EXTERNAL"));
            labTestRepository.saveAll(labTests);
        }
        auditCreatedTests(savedPrescription, labTests, tenantId);

        log.info("Receptionist lab registration created: id={}, patientId={}, tests={}, billingId={}, invoiceNumber={}",
                savedPrescription.getId(), patient.getId(), labTests.size(),
                savedBilling != null ? savedBilling.getId() : null,
                savedBilling != null ? savedBilling.getInvoiceNumber() : "NONE_EXTERNAL");

        LabPrescriptionResponse response = mapToResponse(savedPrescription);
        if (savedBilling != null) {
            response.setBillingId(savedBilling.getId());
            response.setInvoiceNumber(savedBilling.getInvoiceNumber());
            response.setTotalAmount(savedBilling.getTotalAmount());
        }
        return response;
    }

    private Billing createDedicatedBillingForLabOrder(Patient patient, Long tenantId) {
        Billing newBilling = Billing.builder()
                .patient(patient)
                .invoiceNumber("INV-LAB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .totalAmount(BigDecimal.ZERO)
                .netAmount(BigDecimal.ZERO)
                .paymentStatus(PaymentStatus.PENDING)
                .build();
        newBilling.setTenantId(tenantId);
        return newBilling;
    }

    // ==================== 7.3: Prescription Retrieval Methods ====================

    @Transactional(readOnly = true)
    public List<LabPrescriptionResponse> getPrescriptionsByPatient(Long patientId) {
        return getPrescriptionsByPatient(patientId, null, null);
    }

    @Transactional(readOnly = true)
    public List<LabPrescriptionResponse> getPrescriptionsByPatient(Long patientId, Long appointmentId, Long admissionId) {
        Long tenantId = TenantContext.getTenantId();
        List<LabPrescription> prescriptions;
        if (admissionId != null) {
            prescriptions = labPrescriptionRepository
                    .findByPatientIdAndIpdAdmissionIdAndTenantIdOrderByCreatedAtDesc(patientId, admissionId, tenantId);
        } else if (appointmentId != null) {
            prescriptions = labPrescriptionRepository
                    .findByPatientIdAndAppointmentIdAndTenantIdOrderByCreatedAtDesc(patientId, appointmentId, tenantId);
        } else {
            prescriptions = labPrescriptionRepository
                    .findByPatientIdAndTenantIdOrderByCreatedAtDesc(patientId, tenantId);
        }
        return prescriptions.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public LabPrescriptionResponse getPrescriptionById(Long id) {
        Long tenantId = TenantContext.getTenantId();
        LabPrescription prescription = labPrescriptionRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabPrescription", "id", id));
        return mapToResponse(prescription);
    }

    // ==================== Helper Methods ====================

    private User getAuthenticatedUser() {
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
    }

    private List<LabService> validateAndFetchLabServices(List<LabPrescriptionItemRequest> items, Long tenantId) {
        List<LabService> labServices = new ArrayList<>();
        for (LabPrescriptionItemRequest item : items) {
            LabService labService = resolveLabService(item, tenantId);
            if (!labService.isActive()) {
                throw new IllegalArgumentException(
                        "Lab service '" + labService.getServiceName() + "' (ID: " + labService.getId() + ") is inactive");
            }
            if (labService.getAvailability() == com.curamatrix.hsm.enums.LabTestAvailability.TEMPORARILY_UNAVAILABLE) {
                String why = (labService.getUnavailableReason() != null && !labService.getUnavailableReason().isBlank())
                        ? (" — " + labService.getUnavailableReason()) : "";
                throw new IllegalArgumentException(
                        "Lab test '" + labService.getServiceName() + "' is temporarily unavailable" + why);
            }
            labServices.add(labService);
        }
        return labServices;
    }

    /**
     * Resolves a requested lab item deterministically by ID (verified against code when provided),
     * by serviceCode, or by materializing the catalog/custom test with its exact price.
     * Never falls back to an unrelated service index in the database.
     */
    private LabService resolveLabService(LabPrescriptionItemRequest item, Long tenantId) {
        String reqCode = item.getServiceCode() != null && !item.getServiceCode().isBlank()
                ? item.getServiceCode().trim().toUpperCase()
                : null;

        if (item.getLabServiceId() != null) {
            Optional<LabService> byId = labServiceRepository.findByIdAndTenantId(item.getLabServiceId(), tenantId);
            if (byId.isPresent()) {
                LabService found = byId.get();
                if (reqCode == null || (found.getServiceCode() != null && found.getServiceCode().equalsIgnoreCase(reqCode))) {
                    return found;
                }
            }
        }

        if (reqCode != null) {
            Optional<LabService> byCode = labServiceRepository.findByServiceCodeAndTenantId(reqCode, tenantId);
            if (byCode.isPresent()) {
                return byCode.get();
            }
            labServiceService.ensureDefaultLabServices(tenantId);
            byCode = labServiceRepository.findByServiceCodeAndTenantId(reqCode, tenantId);
            if (byCode.isPresent()) {
                return byCode.get();
            }
        }

        if (item.getLabServiceId() != null) {
            labServiceService.ensureDefaultLabServices(tenantId);
            Optional<LabService> retryById = labServiceRepository.findByIdAndTenantId(item.getLabServiceId(), tenantId);
            if (retryById.isPresent()) {
                LabService found = retryById.get();
                if (reqCode == null || (found.getServiceCode() != null && found.getServiceCode().equalsIgnoreCase(reqCode))) {
                    return found;
                }
            }
        }

        if (item.getServiceName() != null && !item.getServiceName().isBlank()) {
            BigDecimal price = item.getCustomPrice();
            if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException(
                        "Price must be greater than 0 for new lab service '" + item.getServiceName().trim() + "'");
            }
            String sanitized = item.getServiceName().trim().toUpperCase().replaceAll("[^A-Z0-9]", "");
            String prefix = sanitized.isEmpty() ? "TEST" : sanitized.substring(0, Math.min(8, sanitized.length()));
            String generatedCode = reqCode != null
                    ? reqCode
                    : "LAB-" + prefix + "-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();

            LabService created = LabService.builder()
                    .serviceName(item.getServiceName().trim())
                    .serviceCode(generatedCode)
                    .category(com.curamatrix.hsm.enums.ServiceCategory.fromString(item.getCategory()))
                    .defaultPrice(price)
                    .active(true)
                    .build();
            created.setTenantId(tenantId);
            return labServiceRepository.save(created);
        }

        throw new ResourceNotFoundException("LabService", "id", item.getLabServiceId());
    }

    private List<LabTest> createLabTests(List<LabPrescriptionItemRequest> items,
                                          List<LabService> labServices,
                                          LabPrescription prescription,
                                          Long tenantId) {
        List<LabTest> labTests = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            LabPrescriptionItemRequest item = items.get(i);
            LabService labService = labServices.get(i);
            String reqFt = item.getFulfillmentType() != null && !item.getFulfillmentType().isBlank()
                    ? item.getFulfillmentType().trim().toUpperCase() : null;
            String catalogFt = (labService.getAvailability() == com.curamatrix.hsm.enums.LabTestAvailability.OUTSOURCED)
                    ? "OUTSOURCED"
                    : (labService.getFulfillmentType() != null && !labService.getFulfillmentType().isBlank()
                            ? labService.getFulfillmentType().toUpperCase() : "IN_HOUSE");
            String effFt = (reqFt != null && java.util.Set.of("IN_HOUSE", "OUTSOURCED", "EXTERNAL").contains(reqFt))
                    ? reqFt : catalogFt;
            String routingSource = reqFt != null ? "MANUAL_OVERRIDE" : "AUTO_CATALOG";

            // Resolve external partner & test mapping for OUTSOURCED tests
            ExternalLabPartner partner = null;
            ExternalLabTestMapping mapping = null;
            if ("OUTSOURCED".equals(effFt)) {
                if (item.getPartnerId() != null) {
                    partner = externalLabPartnerRepository.findByIdAndTenantId(item.getPartnerId(), tenantId).orElse(null);
                    if (partner != null) {
                        mapping = externalLabTestMappingRepository
                                .findByTenantIdAndPartnerIdAndLabServiceId(tenantId, partner.getId(), labService.getId())
                                .orElse(null);
                    }
                } else {
                    List<ExternalLabTestMapping> maps = externalLabTestMappingRepository
                            .findByTenantIdAndLabServiceIdAndActiveTrueOrderByPrimaryDescIdAsc(tenantId, labService.getId());
                    if (!maps.isEmpty()) {
                        mapping = maps.get(0);
                        partner = mapping.getPartner();
                    } else if (labService.getDefaultPartnerId() != null) {
                        partner = externalLabPartnerRepository.findByIdAndTenantId(labService.getDefaultPartnerId(), tenantId).orElse(null);
                    }
                }
            }

            String effPartner = partner != null ? partner.getName()
                    : ((item.getPartnerLabName() != null && !item.getPartnerLabName().isBlank())
                            ? item.getPartnerLabName().trim() : labService.getPartnerLabName());

            com.curamatrix.hsm.enums.LabBillingResponsibility resp = com.curamatrix.hsm.enums.LabBillingResponsibility.HOSPITAL_COLLECTS;
            if ("EXTERNAL".equals(effFt)) {
                resp = com.curamatrix.hsm.enums.LabBillingResponsibility.DIRECT_PATIENT_PAY;
            } else if (item.getBillingResponsibility() != null && !item.getBillingResponsibility().isBlank()) {
                resp = com.curamatrix.hsm.enums.LabBillingResponsibility.valueOf(item.getBillingResponsibility().trim().toUpperCase());
            } else if (mapping != null && mapping.getBillingResponsibility() != null) {
                resp = mapping.getBillingResponsibility();
            } else if (labService.getDefaultBillingResponsibility() != null) {
                resp = labService.getDefaultBillingResponsibility();
            } else if (partner != null && partner.getDefaultBillingResponsibility() != null) {
                resp = partner.getDefaultBillingResponsibility();
            }

            boolean isExternal = "EXTERNAL".equals(effFt) || resp == com.curamatrix.hsm.enums.LabBillingResponsibility.DIRECT_PATIENT_PAY;
            boolean pkgCovered = Boolean.TRUE.equals(item.getPackageCovered());

            BigDecimal purchaseCost = BigDecimal.ZERO;
            if ("OUTSOURCED".equals(effFt)) {
                purchaseCost = (mapping != null && mapping.getPurchasePrice() != null) ? mapping.getPurchasePrice()
                        : (labService.getDefaultPurchasePrice() != null ? labService.getDefaultPurchasePrice() : BigDecimal.ZERO);
            }

            BigDecimal resolvedPrice;
            if (isExternal || pkgCovered) {
                resolvedPrice = BigDecimal.ZERO;
            } else if (item.getCustomPrice() != null && item.getCustomPrice().compareTo(BigDecimal.ZERO) > 0) {
                resolvedPrice = item.getCustomPrice();
            } else if (mapping != null && mapping.getPatientPrice() != null && mapping.getPatientPrice().compareTo(BigDecimal.ZERO) > 0) {
                resolvedPrice = mapping.getPatientPrice();
            } else {
                resolvedPrice = labServiceService.resolvePrice(labService.getId(), tenantId);
            }

            Integer tatHours = (mapping != null && mapping.getTatHours() != null) ? mapping.getTatHours()
                    : (labService.getDefaultTurnaroundHours() != null ? labService.getDefaultTurnaroundHours()
                            : (partner != null ? partner.getDefaultTatHours() : null));
            java.time.LocalDateTime expectedReportAt = (tatHours != null && tatHours > 0)
                    ? java.time.LocalDateTime.now().plusHours(tatHours) : null;

            String codePrefix = labService.getServiceCode() != null
                    ? labService.getServiceCode().replaceAll("[^A-Za-z0-9]", "")
                    : "LAB";
            String barcode = "SMP-" + codePrefix.substring(0, Math.min(8, codePrefix.length()))
                    + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

            Long hospitalInvestigationId = null;
            Long templateVersionId = null;
            String templateSnapshotJson = null;

            Optional<HospitalInvestigation> hospInvOpt = hospitalInvestigationRepository
                    .findByLabServiceIdAndTenantId(labService.getId(), tenantId);
            if (hospInvOpt.isPresent()) {
                HospitalInvestigation hi = hospInvOpt.get();
                hospitalInvestigationId = hi.getId();
                Long activeVerId = investigationTemplateRepository
                        .findByHospitalInvestigationIdAndTenantIdAndActiveTrue(hi.getId(), tenantId)
                        .map(InvestigationTemplate::getActivePublishedVersionId)
                        .orElse(null);
                if (activeVerId != null) {
                    templateVersionId = activeVerId;
                    try {
                        TemplateVersionDto verDto = investigationTemplateService
                                .getVersionDetail(activeVerId, tenantId, false);
                        templateSnapshotJson = objectMapper.writeValueAsString(verDto);
                    } catch (Exception ex) {
                        log.warn("Failed to capture template snapshot for labService={}: {}",
                                labService.getId(), ex.getMessage());
                    }
                }
            }

            LabTest labTest = LabTest.builder()
                    .labPrescription(prescription)
                    .labService(labService)
                    .testDate(LocalDate.now())
                    .notes(item.getNotes())
                    .billedPrice(resolvedPrice)
                    .fulfillmentType(effFt)
                    .partner(partner)
                    .partnerLabName(effPartner)
                    .routingSource(routingSource)
                    .billingResponsibility(resp)
                    .purchaseCost(purchaseCost)
                    .expectedTatHours(tatHours)
                    .expectedReportAt(expectedReportAt)
                    .sampleStatus(com.curamatrix.hsm.enums.SampleTrackingStatus.PENDING_COLLECTION)
                    .packageCovered(pkgCovered)
                    .packageExclusionNote(item.getPackageExclusionNote())
                    .hospitalInvestigationId(hospitalInvestigationId)
                    .templateVersionId(templateVersionId)
                    .specimenBarcode(barcode)
                    .templateSnapshotJson(templateSnapshotJson)
                    .build();
            labTest.setTenantId(tenantId);
            labTests.add(labTest);
        }
        return labTests;
    }

    private Billing findOrCreateBillingForAppointment(Appointment appointment, Patient patient, Long tenantId) {
        return billingRepository.findByAppointmentIdAndTenantId(appointment.getId(), tenantId)
                .orElseGet(() -> {
                    Billing newBilling = Billing.builder()
                            .appointment(appointment)
                            .patient(patient)
                            .invoiceNumber("INV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                            .totalAmount(BigDecimal.ZERO)
                            .netAmount(BigDecimal.ZERO)
                            .paymentStatus(PaymentStatus.PENDING)
                            .build();
                    newBilling.setTenantId(tenantId);
                    return newBilling;
                });
    }

    private Billing findOrCreateBillingForPatient(Patient patient, Long tenantId) {
        // Find the most recent pending billing for this patient (without appointment)
        List<Billing> patientBillings = billingRepository.findAllByPatientIdAndTenantId(patient.getId(), tenantId);
        return patientBillings.stream()
                .filter(b -> b.getAppointment() == null && b.getPaymentStatus() == PaymentStatus.PENDING)
                .findFirst()
                .orElseGet(() -> {
                    Billing newBilling = Billing.builder()
                            .patient(patient)
                            .invoiceNumber("INV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                            .totalAmount(BigDecimal.ZERO)
                            .netAmount(BigDecimal.ZERO)
                            .paymentStatus(PaymentStatus.PENDING)
                            .build();
                    newBilling.setTenantId(tenantId);
                    return newBilling;
                });
    }

    private boolean isPatientBillable(LabTest labTest) {
        return !"EXTERNAL".equalsIgnoreCase(labTest.getFulfillmentType())
                && labTest.getBillingResponsibility() != com.curamatrix.hsm.enums.LabBillingResponsibility.DIRECT_PATIENT_PAY
                && !Boolean.TRUE.equals(labTest.getPackageCovered())
                && labTest.getBilledPrice() != null
                && labTest.getBilledPrice().compareTo(BigDecimal.ZERO) > 0;
    }

    private Optional<Billing> findActiveIpdBilling(Long patientId, Long tenantId) {
        return ipdAdmissionRepository.findByStatusAndTenantId(com.curamatrix.hsm.enums.AdmissionStatus.ADMITTED, tenantId).stream()
                .filter(a -> a.getPatient().getId().equals(patientId))
                .findFirst()
                .flatMap(a -> billingRepository.findByIpdAdmissionIdAndTenantId(a.getId(), tenantId));
    }

    private void linkBillingItemIds(List<LabTest> labTests, Billing savedBilling) {
        List<BillingItem> labItems = savedBilling.getItems().stream()
                .filter(i -> i.getItemType() == BillingItemType.LAB)
                .collect(Collectors.toList());
        java.util.Set<Long> alreadyAssigned = labTests.stream()
                .map(LabTest::getBillingItemId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        for (LabTest t : labTests) {
            if (!isPatientBillable(t) || t.getBillingItemId() != null) continue;
            String expectedDesc = buildBillingDescription(t, t.getLabService());
            Optional<BillingItem> match = labItems.stream()
                    .filter(i -> i.getId() != null && !alreadyAssigned.contains(i.getId()))
                    .filter(i -> i.getPaymentStatus() != PaymentStatus.PAID)
                    .filter(i -> expectedDesc.equals(i.getDescription())
                            && i.getAmount() != null && i.getAmount().compareTo(t.getBilledPrice()) == 0)
                    .reduce((a, b) -> b);
            if (match.isEmpty()) {
                match = labItems.stream()
                        .filter(i -> i.getId() != null && !alreadyAssigned.contains(i.getId()))
                        .filter(i -> expectedDesc.equals(i.getDescription())
                                && i.getAmount() != null && i.getAmount().compareTo(t.getBilledPrice()) == 0)
                        .reduce((a, b) -> b);
            }
            match.ifPresent(item -> {
                t.setBillingItemId(item.getId());
                alreadyAssigned.add(item.getId());
                labItems.remove(item);
            });
        }
        labTestRepository.saveAll(labTests);
    }

    private String buildBillingDescription(LabTest labTest, LabService labService) {
        return labService.getServiceName()
                + ("OUTSOURCED".equalsIgnoreCase(labTest.getFulfillmentType()) && labTest.getPartnerLabName() != null
                        ? " (Outsourced: " + labTest.getPartnerLabName() + ")" : "");
    }

    private void auditCreatedTests(LabPrescription rx, List<LabTest> tests, Long tenantId) {
        for (LabTest t : tests) {
            labAuditService.record(tenantId, "LAB_TEST_ROUTING", t.getId(), "ORDER_ROUTED",
                    "Ordered " + t.getLabService().getServiceName()
                            + " → " + t.getFulfillmentType()
                            + (t.getPartnerLabName() != null ? " (" + t.getPartnerLabName() + ")" : "")
                            + " [" + t.getRoutingSource() + "]",
                    null, java.util.Map.of(
                            "prescriptionId", rx.getId(),
                            "fulfillmentType", t.getFulfillmentType(),
                            "billingResponsibility", t.getBillingResponsibility() != null ? t.getBillingResponsibility().name() : "HOSPITAL_COLLECTS",
                            "billedPrice", t.getBilledPrice() != null ? t.getBilledPrice() : BigDecimal.ZERO,
                            "purchaseCost", t.getPurchaseCost() != null ? t.getPurchaseCost() : BigDecimal.ZERO,
                            "billingContext", t.getBillingContext() != null ? t.getBillingContext() : "OPD"));
        }
    }

    private void createBillingItems(List<LabTest> labTests, List<LabService> labServices, Billing billing) {
        BigDecimal totalLabAmount = BigDecimal.ZERO;
        for (int i = 0; i < labTests.size(); i++) {
            LabTest labTest = labTests.get(i);
            LabService labService = labServices.get(i);
            // Skip direct-pay / external / package-covered items (prevents duplicate or erroneous billing)
            if (!isPatientBillable(labTest) || labTest.getBillingItemId() != null) {
                continue;
            }
            String desc = buildBillingDescription(labTest, labService);
            BillingItem billingItem = BillingItem.builder()
                    .billing(billing)
                    .description(desc)
                    .amount(labTest.getBilledPrice())
                    .quantity(1)
                    .itemType(BillingItemType.LAB)
                    .build();
            billing.getItems().add(billingItem);
            totalLabAmount = totalLabAmount.add(labTest.getBilledPrice());
        }

        // Update billing totals
        BigDecimal currentTotal = billing.getTotalAmount() != null ? billing.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal newTotal = currentTotal.add(totalLabAmount);
        BigDecimal discount = billing.getDiscount() != null ? billing.getDiscount() : BigDecimal.ZERO;
        BigDecimal tax = billing.getTax() != null ? billing.getTax() : BigDecimal.ZERO;
        BigDecimal newNet = newTotal.subtract(discount).add(tax);
        billing.setTotalAmount(newTotal);
        billing.setNetAmount(newNet);

        // Recalculate payment status so newly added unpaid lab items never inherit PAID from an earlier settled invoice
        if (totalLabAmount.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal paidAmount = billing.getPaidAmount() != null ? billing.getPaidAmount() : BigDecimal.ZERO;
            BigDecimal balance = newNet.subtract(paidAmount);
            if (balance.compareTo(BigDecimal.ZERO) <= 0) {
                billing.setPaymentStatus(PaymentStatus.PAID);
            } else if (paidAmount.compareTo(BigDecimal.ZERO) > 0) {
                billing.setPaymentStatus(PaymentStatus.PARTIAL);
                billing.setPaidAt(null);
            } else {
                billing.setPaymentStatus(PaymentStatus.PENDING);
                billing.setPaidAt(null);
            }
        }
    }

    // ==================== DTO Mapping ====================

    private LabPrescriptionResponse mapToResponse(LabPrescription prescription) {
        return LabPrescriptionResponse.builder()
                .id(prescription.getId())
                .patientId(prescription.getPatient().getId())
                .patientName(prescription.getPatient().getFirstName() + " " + prescription.getPatient().getLastName())
                .doctorId(prescription.getDoctor() != null ? prescription.getDoctor().getId() : null)
                .doctorName(prescription.getDoctor() != null ? prescription.getDoctor().getUser().getFullName() : null)
                .appointmentId(prescription.getAppointment() != null ? prescription.getAppointment().getId() : null)
                .ipdAdmissionId(prescription.getIpdAdmission() != null ? prescription.getIpdAdmission().getId() : null)
                .admissionNumber(prescription.getIpdAdmission() != null ? prescription.getIpdAdmission().getAdmissionNumber() : null)
                .consultationId(prescription.getConsultationId())
                .supplementary(Boolean.TRUE.equals(prescription.getSupplementary()))
                .supplementaryReason(prescription.getSupplementaryReason())
                .createdByName(prescription.getCreatedBy().getFullName())
                .createdAt(prescription.getCreatedAt())
                .labTests(prescription.getLabTests().stream()
                        .map(this::mapLabTestToResponse)
                        .collect(Collectors.toList()))
                .build();
    }

    private LabTestResponse mapLabTestToResponse(LabTest labTest) {
        return LabTestResponse.builder()
                .id(labTest.getId())
                .labServiceId(labTest.getLabService().getId())
                .serviceCode(labTest.getLabService().getServiceCode())
                .hospitalInvestigationId(labTest.getHospitalInvestigationId())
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
                .billingResponsibility(labTest.getBillingResponsibility() != null ? labTest.getBillingResponsibility().name() : null)
                .sampleStatus(labTest.getSampleStatus() != null ? labTest.getSampleStatus().name() : null)
                .billingItemId(labTest.getBillingItemId())
                .billingContext(labTest.getBillingContext())
                .packageCovered(labTest.getPackageCovered())
                .startedAt(labTest.getStartedAt())
                .completedAt(labTest.getCompletedAt())
                .createdAt(labTest.getCreatedAt())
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
