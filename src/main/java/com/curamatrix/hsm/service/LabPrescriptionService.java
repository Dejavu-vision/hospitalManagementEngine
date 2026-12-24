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
    private final UserRepository userRepository;
    private final HospitalInvestigationRepository hospitalInvestigationRepository;
    private final InvestigationTemplateRepository investigationTemplateRepository;
    private final InvestigationTemplateService investigationTemplateService;
    private final ObjectMapper objectMapper;

    // ==================== 7.1: Doctor Digital Prescription Workflow ====================

    @Transactional
    public LabPrescriptionResponse createDoctorPrescription(LabPrescriptionRequest request) {
        Long tenantId = TenantContext.getTenantId();
        User currentUser = getAuthenticatedUser();

        // Look up patient
        Patient patient = patientRepository.findByIdAndTenantId(request.getPatientId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", request.getPatientId()));

        // Look up appointment
        Appointment appointment = appointmentRepository.findById(request.getAppointmentId())
                .filter(a -> a.getTenantId().equals(tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", request.getAppointmentId()));

        // Look up doctor from authenticated user
        Doctor doctor = doctorRepository.findByUserId(currentUser.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Doctor", "userId", currentUser.getId()));

        // Validate all lab services are active and resolve prices
        List<LabService> labServices = validateAndFetchLabServices(request.getItems(), tenantId);

        // Create LabPrescription
        LabPrescription prescription = LabPrescription.builder()
                .patient(patient)
                .doctor(doctor)
                .appointment(appointment)
                .createdBy(currentUser)
                .build();
        prescription.setTenantId(tenantId);

        // Create LabTests
        List<LabTest> labTests = createLabTests(request.getItems(), labServices, prescription, tenantId);
        prescription.setLabTests(labTests);

        LabPrescription savedPrescription = labPrescriptionRepository.save(prescription);

        // Only create/update a lab invoice if at least one non-EXTERNAL billable test exists
        boolean hasBillableTest = labTests.stream()
                .anyMatch(t -> !"EXTERNAL".equalsIgnoreCase(t.getFulfillmentType()));
        Billing savedBilling = null;
        if (hasBillableTest) {
            Billing billing = findOrCreateBillingForAppointment(appointment, patient, tenantId);
            createBillingItems(labTests, labServices, billing);
            savedBilling = billingRepository.save(billing);
        }

        log.info("Doctor prescription created: id={}, patientId={}, appointmentId={}, tests={}",
                savedPrescription.getId(), patient.getId(), appointment.getId(), labTests.size());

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

        // Validate all lab services are active and resolve prices
        List<LabService> labServices = validateAndFetchLabServices(request.getItems(), tenantId);

        // Create LabPrescription with doctor = null (handwritten origin)
        LabPrescription prescription = LabPrescription.builder()
                .patient(patient)
                .doctor(null)
                .appointment(null)
                .createdBy(currentUser)
                .build();
        prescription.setTenantId(tenantId);

        // Create LabTests
        List<LabTest> labTests = createLabTests(request.getItems(), labServices, prescription, tenantId);
        prescription.setLabTests(labTests);

        LabPrescription savedPrescription = labPrescriptionRepository.save(prescription);

        // Create dedicated Billing only when at least one non-EXTERNAL test is present
        boolean hasBillableTest = labTests.stream()
                .anyMatch(t -> !"EXTERNAL".equalsIgnoreCase(t.getFulfillmentType()));
        Billing savedBilling = null;
        if (hasBillableTest) {
            Billing billing = createDedicatedBillingForLabOrder(patient, tenantId);
            createBillingItems(labTests, labServices, billing);
            savedBilling = billingRepository.save(billing);
        }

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
        Long tenantId = TenantContext.getTenantId();
        List<LabPrescription> prescriptions = labPrescriptionRepository
                .findByPatientIdAndTenantIdOrderByCreatedAtDesc(patientId, tenantId);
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
            String effFt = (reqFt != null && java.util.Set.of("IN_HOUSE", "OUTSOURCED", "EXTERNAL").contains(reqFt))
                    ? reqFt
                    : (labService.getFulfillmentType() != null && !labService.getFulfillmentType().isBlank()
                            ? labService.getFulfillmentType().toUpperCase() : "IN_HOUSE");
            String effPartner = (item.getPartnerLabName() != null && !item.getPartnerLabName().isBlank())
                    ? item.getPartnerLabName().trim() : labService.getPartnerLabName();
            boolean isExternal = "EXTERNAL".equals(effFt);

            BigDecimal resolvedPrice = isExternal
                    ? BigDecimal.ZERO
                    : ((item.getCustomPrice() != null && item.getCustomPrice().compareTo(BigDecimal.ZERO) > 0)
                            ? item.getCustomPrice()
                            : labServiceService.resolvePrice(labService.getId(), tenantId));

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
                    .partnerLabName(effPartner)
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

    private void createBillingItems(List<LabTest> labTests, List<LabService> labServices, Billing billing) {
        BigDecimal totalLabAmount = BigDecimal.ZERO;
        for (int i = 0; i < labTests.size(); i++) {
            LabTest labTest = labTests.get(i);
            LabService labService = labServices.get(i);
            // EXTERNAL (patient goes outside, self-pay) tests are NEVER billed by the hospital
            if ("EXTERNAL".equalsIgnoreCase(labTest.getFulfillmentType())) {
                continue;
            }
            String desc = labService.getServiceName()
                    + ("OUTSOURCED".equalsIgnoreCase(labTest.getFulfillmentType()) && labTest.getPartnerLabName() != null
                            ? " (Outsourced: " + labTest.getPartnerLabName() + ")" : "");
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
        billing.setTotalAmount(newTotal);
        billing.setNetAmount(newTotal.subtract(discount).add(tax));
    }

    // ==================== DTO Mapping ====================

    private LabPrescriptionResponse mapToResponse(LabPrescription prescription) {
        return LabPrescriptionResponse.builder()
                .id(prescription.getId())
                .patientId(prescription.getPatient().getId())
                .patientName(prescription.getPatient().getFirstName() + " " + prescription.getPatient().getLastName())
                .doctorId(prescription.getDoctor() != null ? prescription.getDoctor().getId() : null)
                .doctorName(prescription.getDoctor() != null ? prescription.getDoctor().getUser().getFullName() : null)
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
                .labServiceName(labTest.getLabService().getServiceName())
                .category(labTest.getLabService().getCategory())
                .status(labTest.getStatus())
                .testDate(labTest.getTestDate())
                .notes(labTest.getNotes())
                .billedPrice(labTest.getBilledPrice())
                .fulfillmentType(labTest.getFulfillmentType() != null ? labTest.getFulfillmentType() : "IN_HOUSE")
                .partnerLabName(labTest.getPartnerLabName())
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
