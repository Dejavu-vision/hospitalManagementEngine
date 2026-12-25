package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.*;
import com.curamatrix.hsm.dto.response.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.*;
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

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class ReceptionDeskService {

    private final DoctorRepository doctorRepository;
    private final DoctorAvailabilityRepository doctorAvailabilityRepository;
    private final AppointmentRepository appointmentRepository;
    private final PatientRegistrationRepository patientRegistrationRepository;
    private final PatientRepository patientRepository;
    private final DepartmentRepository departmentRepository;
    private final HospitalServiceRepository hospitalServiceRepository;
    
    private final BillingService billingService;
    private final PatientService patientService;
    private final AppointmentService appointmentService;
    private final CatalogResolverService catalogResolver;
    private final BillingRepository billingRepository;

    /**
     * Builds the composite booking context for a patient in a single request lifecycle.
     * Executes 5 queries: departments, doctors, availability, queue lengths, case paper.
     */
    public BookingContextResponse getBookingContext(Long patientId) {
        Long tenantId = TenantContext.getTenantId();
        log.info("Building booking context for patient {} in tenant {}", patientId, tenantId);

        // Validate patient exists (if not 0)
        if (patientId != null && patientId > 0) {
            patientRepository.findByIdAndTenantId(patientId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));
        }

        // Query 1: Active departments for this tenant only
        List<Department> departments = departmentRepository.findByTenantIdAndIsActiveTrue(tenantId);

        // Query 2: All doctors for this tenant with user + department eagerly fetched in 1 query
        List<Doctor> doctors = doctorRepository.findWithUserAndDepartmentByTenantId(tenantId);

        // Query 3: Today's availability records for this tenant
        LocalDate today = LocalDate.now();
        List<DoctorAvailability> availabilities = doctorAvailabilityRepository
                .findByAvailabilityDateAndTenantId(today, tenantId);

        // Query 4: Queue lengths per doctor for today
        List<Object[]> queueData = appointmentRepository
                .findQueueLengthsByTenant(today, tenantId);

        // Query 5: Patient's latest active registration (case paper) - skip if new patient
        Optional<PatientRegistration> registration = (patientId != null && patientId > 0)
                ? patientRegistrationRepository.findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patientId, tenantId)
                : Optional.empty();

        // Build lookup maps for efficient assembly
        Map<Long, DoctorAvailability> availabilityByDoctorId = availabilities.stream()
                .collect(Collectors.toMap(
                        a -> a.getDoctor().getId(),
                        a -> a,
                        (a1, a2) -> a1 // in case of duplicates, take first
                ));

        Map<Long, Long> queueLengthByDoctorId = new HashMap<>();
        for (Object[] row : queueData) {
            Long doctorId = (Long) row[0];
            Long count = (Long) row[1];
            queueLengthByDoctorId.put(doctorId, count);
        }

        // Group doctors by department
        Map<Long, List<Doctor>> doctorsByDeptId = doctors.stream()
                .filter(d -> d.getDepartment() != null)
                .collect(Collectors.groupingBy(d -> d.getDepartment().getId()));

        // Pre-resolve consultation & registration fees in 4 flat queries (outside department loop)
        List<HospitalService> consultServices = hospitalServiceRepository
                .findAllByItemTypeAndTenantIdAndActiveTrue(BillingItemType.CONSULTATION, tenantId);
        List<HospitalService> regServices = hospitalServiceRepository
                .findAllByItemTypeAndTenantIdAndActiveTrue(BillingItemType.REGISTRATION, tenantId);
        // Global fallbacks: legacy well-known code first, then any Hospital-wide
        // (department-less) service of the matching type added via the admin catalog.
        BigDecimal fallbackConsultFee = hospitalServiceRepository
                .findByServiceCodeAndTenantIdAndActiveTrue("CONSULT", tenantId)
                .map(HospitalService::getPrice)
                .orElseGet(() -> consultServices.stream()
                        .filter(s -> s.getDepartment() == null)
                        .findFirst()
                        .map(HospitalService::getPrice)
                        .orElse(null));
        BigDecimal fallbackRegFee = hospitalServiceRepository
                .findByServiceCodeAndTenantIdAndActiveTrue("REG_FEE", tenantId)
                .map(HospitalService::getPrice)
                .orElseGet(() -> regServices.stream()
                        .filter(s -> s.getDepartment() == null)
                        .findFirst()
                        .map(HospitalService::getPrice)
                        .orElse(null));

        Map<Long, BigDecimal> consultByServiceDept = new HashMap<>();
        for (HospitalService s : consultServices) {
            if (s.getDepartment() != null) consultByServiceDept.putIfAbsent(s.getDepartment().getId(), s.getPrice());
        }
        Map<Long, BigDecimal> regByServiceDept = new HashMap<>();
        for (HospitalService s : regServices) {
            if (s.getDepartment() != null) regByServiceDept.putIfAbsent(s.getDepartment().getId(), s.getPrice());
        }

        Map<Long, BigDecimal> consultFeeByDeptId = new HashMap<>();
        Map<Long, BigDecimal> regFeeByDeptId = new HashMap<>();
        for (Department dept : departments) {
            BigDecimal cFee = consultByServiceDept.getOrDefault(dept.getId(), fallbackConsultFee);
            if (cFee != null) consultFeeByDeptId.put(dept.getId(), cFee);
            BigDecimal rFee = regByServiceDept.getOrDefault(dept.getId(), fallbackRegFee);
            if (rFee != null) regFeeByDeptId.put(dept.getId(), rFee);
        }

        // Assemble departments with doctors
        List<BookingContextResponse.DepartmentWithDoctors> deptResponses = departments.stream()
                .map(dept -> {
                    List<Doctor> deptDoctors = doctorsByDeptId.getOrDefault(dept.getId(), Collections.emptyList());

                    List<BookingContextResponse.DoctorInfo> doctorInfos = deptDoctors.stream()
                            .map(doctor -> {
                                DoctorAvailability avail = availabilityByDoctorId.get(doctor.getId());
                                // Default: if no availability record, doctor is assumed present & AVAILABLE.
                                // The receptionist can explicitly mark OFFLINE if needed.
                                boolean presentToday = avail == null || Boolean.TRUE.equals(avail.getIsPresent());
                                DoctorStatus status = avail != null ? avail.getStatus() : DoctorStatus.AVAILABLE;
                                String statusNote = avail != null ? avail.getStatusNote() : null;
                                int queueLength = queueLengthByDoctorId
                                        .getOrDefault(doctor.getId(), 0L).intValue();

                                // Consultation fee priority: Doctor's personal custom fee (when set > 0) >
                                // Service Catalog rate (department-specific, then Hospital-wide fallback) > ₹0
                                BigDecimal docFee = doctor.getConsultationFee();
                                BigDecimal catalogFee = consultFeeByDeptId.get(dept.getId());
                                BigDecimal effectiveFee = (docFee != null && docFee.compareTo(BigDecimal.ZERO) > 0)
                                        ? docFee
                                        : ((catalogFee != null && catalogFee.compareTo(BigDecimal.ZERO) > 0) ? catalogFee : BigDecimal.ZERO);

                                return BookingContextResponse.DoctorInfo.builder()
                                        .doctorId(doctor.getId())
                                        .doctorName(doctor.getUser().getFullName())
                                        .qualification(doctor.getQualification())
                                        .consultationFee(effectiveFee)
                                        .presentToday(presentToday)
                                        .status(status)
                                        .statusNote(statusNote)
                                        .activeQueueLength(queueLength)
                                        .build();
                            })
                            .collect(Collectors.toList());

                    return BookingContextResponse.DepartmentWithDoctors.builder()
                            .departmentId(dept.getId())
                            .departmentName(dept.getName())
                            .registrationFee(regFeeByDeptId.get(dept.getId())) // null if no dept override
                            .doctors(doctorInfos)
                            .build();
                })
                .collect(Collectors.toList());

        // Build case paper status
        BookingContextResponse.CasePaperStatus casePaperStatus = buildCasePaperStatus(registration);

        // Fetch registration fee amount from Service Catalog (₹0 if not configured).
        // Honors department-linked REGISTRATION services, the legacy REG_FEE code,
        // and any Hospital-wide REGISTRATION service added via the admin catalog.
        HospitalService regService = catalogResolver.resolveRegistrationFee(null, tenantId);
        BigDecimal regFee = regService != null ? regService.getPrice() : BigDecimal.ZERO;

        // Query 6: Previous visit analysis for automatic follow-up detection
        BookingContextResponse.PreviousVisitInfo previousVisit = null;
        if (patientId != null && patientId > 0) {
            try {
                List<com.curamatrix.hsm.entity.Appointment> recent =
                        appointmentRepository.findTopByPatientIdAndTenantIdOrderByAppointmentDateDesc(
                                patientId, tenantId, org.springframework.data.domain.PageRequest.of(0, 1));
                if (!recent.isEmpty()) {
                    com.curamatrix.hsm.entity.Appointment appt = recent.get(0);
                    LocalDate vDate = appt.getAppointmentDate();
                    Long daysAgo = vDate != null ? java.time.temporal.ChronoUnit.DAYS.between(vDate, LocalDate.now()) : null;
                    boolean withinWindow = daysAgo != null && daysAgo <= 14;
                    Long dId = appt.getDoctor() != null ? appt.getDoctor().getId() : null;
                    String dName = (appt.getDoctor() != null && appt.getDoctor().getUser() != null)
                            ? appt.getDoctor().getUser().getFullName() : null;
                    Long deptId = (appt.getDoctor() != null && appt.getDoctor().getDepartment() != null)
                            ? appt.getDoctor().getDepartment().getId() : null;
                    String deptName = (appt.getDoctor() != null && appt.getDoctor().getDepartment() != null)
                            ? appt.getDoctor().getDepartment().getName() : null;

                    previousVisit = BookingContextResponse.PreviousVisitInfo.builder()
                            .appointmentId(appt.getId())
                            .visitDate(vDate)
                            .daysAgo(daysAgo)
                            .withinFollowUpWindow(withinWindow)
                            .doctorId(dId)
                            .doctorName(dName)
                            .departmentId(deptId)
                            .departmentName(deptName)
                            .status(appt.getStatus() != null ? appt.getStatus().name() : null)
                            .build();
                }
            } catch (Exception e) {
                log.warn("Could not determine previous visit for booking context patient {}: {}", patientId, e.getMessage());
            }
        }

        return BookingContextResponse.builder()
                .patientId(patientId)
                .casePaper(casePaperStatus)
                .registrationFee(regFee)
                .departments(deptResponses)
                .previousVisit(previousVisit)
                .build();
    }

    /**
     * Creates a case paper (patient registration billing) for a patient.
     * This is called from the frontend "+ Create Case Paper" / "Renew" button.
     * It creates the billing, marks it as PAID immediately (registration fee collected at desk),
     * and issues the case paper right away.
     */
    @Transactional
    public CasePaperResponse createCasePaper(Long patientId, String paymentMethod) {
        Long tenantId = TenantContext.getTenantId();
        log.info("Creating case paper for patient {} in tenant {}", patientId, tenantId);

        // Validate patient exists
        Patient patient = patientRepository.findByIdAndTenantId(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));

        // Delegate to BillingService to create the registration billing
        Billing billing = billingService.createRegistrationBilling(patient, tenantId, paymentMethod);

        // Immediately issue the case paper (the receptionist is creating it explicitly)
        billingService.issueNewCasePaperForPatient(patient, billing, tenantId);

        // Fetch the newly created patient registration to get issuedAt and expiresAt
        PatientRegistration registration = patientRegistrationRepository
                .findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patientId, tenantId)
                .orElseThrow(() -> new RuntimeException("Case paper was not created successfully"));

        return CasePaperResponse.builder()
                .registrationId(registration.getId())
                .billingId(billing.getId())
                .invoiceNumber(billing.getInvoiceNumber())
                .issuedAt(registration.getIssuedAt())
                .expiresAt(registration.getExpiresAt())
                .amount(billing.getTotalAmount())
                .paymentStatus(billing.getPaymentStatus())
                .build();
    }

    @Transactional
    public void cancelCasePaper(Long patientId) {
        Long tenantId = TenantContext.getTenantId();
        log.info("Cancelling case paper for patient {} in tenant {}", patientId, tenantId);

        PatientRegistration registration = patientRegistrationRepository
                .findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Active Case Paper", "patientId", patientId));

        registration.setActive(false);
        patientRegistrationRepository.save(registration);

        if (registration.getBilling() != null) {
            billingService.cancelBilling(registration.getBilling().getId(), tenantId);
        }
    }

    /**
     * Deactivates the active case paper for a patient (called from DELETE /api/reception/case-paper/patient/{id}).
     */
    @Transactional
    public void deleteCasePaper(Long patientId, Long tenantId) {
        log.info("Deactivating case paper for patient {} in tenant {}", patientId, tenantId);
        PatientRegistration registration = patientRegistrationRepository
                .findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Active Case Paper", "patientId", patientId));
        registration.setActive(false);
        patientRegistrationRepository.save(registration);
    }

    /**
     * Executes atomic patient registration (or update), walk-in token issuance, and payment collection.
     * Prevents partial registrations and ensures data consistency across Clinical and Financial modules.
     */
    @Transactional
    public UnifiedRegistrationResponse unifiedRegistration(UnifiedRegistrationRequest request) {
        Long tenantId = TenantContext.getTenantId();
        log.info("Executing unified registration for tenant {}", tenantId);

        // 1. Patient Stage
        PatientResponse patient;
        if (request.getExistingPatientId() != null) {
            patient = patientService.updatePatient(request.getExistingPatientId(), request.getPatient());
        } else {
            patient = patientService.registerPatient(request.getPatient());
        }

        // 2. Token Stage
        WalkInRequest walkInReq = new WalkInRequest();
        walkInReq.setPatientId(patient.getId());
        walkInReq.setDepartmentId(request.getDepartmentId());
        walkInReq.setDoctorId(request.getDoctorId());
        walkInReq.setFollowUp(request.isFollowUp());
        walkInReq.setNotes(request.getNotes());
        walkInReq.setBlockedTokenNumber(request.getBlockedTokenNumber());
        // Set payNow to false initially — we handle payment explicitly below
        walkInReq.setPayNow(false); 

        AppointmentResponse appt = appointmentService.createWalkIn(walkInReq);

        // 3. Payment Stage
        Long billingId = appt.getBillingId();
        BillingResponse finalBilling = null;
        
        // If billing was created (not a free follow-up) and a positive payment amount is provided
        boolean hasPositivePayment = request.getPaidAmount() != null
                && request.getPaidAmount().compareTo(BigDecimal.ZERO) > 0;
        if (billingId != null && hasPositivePayment) {
            if (request.getPaymentMethod() == null || request.getPaymentMethod().isBlank()) {
                throw new IllegalArgumentException("Payment method is required when paying an amount greater than 0.");
            }
            CollectPaymentRequest payReq = CollectPaymentRequest.builder()
                    .paymentMethod(request.getPaymentMethod().trim())
                    .amount(request.getPaidAmount())
                    .remarks(request.getPaymentRemarks() != null ? request.getPaymentRemarks() : "Unified Registration Payment")
                    .build();
            
            finalBilling = billingService.collectPayment(billingId, payReq, tenantId);
        } else if (billingId != null) {
            // Bill exists but no payment processed yet (pay later / skip payment / ₹0)
            finalBilling = billingService.getInvoiceById(billingId, tenantId);
        }

        // 4. Case Paper Stage — always ensure case paper exists after registration
        // The case paper is a clinical entitlement (allows consultation today),
        // independent of whether the registration fee has been paid yet.
        PatientRegistration registration = patientRegistrationRepository
                .findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patient.getId(), tenantId)
                .orElse(null);

        boolean hasValidCasePaper = registration != null && !registration.isExpired();

        if (!hasValidCasePaper && !request.isFollowUp()) {
            // Patient just registered — issue a case paper now
            Patient patientEntity = patientRepository.findByIdAndTenantId(patient.getId(), tenantId)
                    .orElse(null);
            if (patientEntity != null) {
                Billing billingEntity = null;
                if (billingId != null) {
                    billingEntity = billingRepository.findById(billingId).orElse(null);
                }
                billingService.issueNewCasePaperForPatient(patientEntity, billingEntity, tenantId);
                // Re-fetch the newly created registration
                registration = patientRegistrationRepository
                        .findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(patient.getId(), tenantId)
                        .orElse(null);
            }
        }

        // 5. Build Response
        UnifiedRegistrationResponse.UnifiedRegistrationResponseBuilder builder = UnifiedRegistrationResponse.builder()
                .patientId(patient.getId())
                .patientName(patient.getFirstName() + " " + patient.getLastName())
                .patient(patient)
                .appointmentId(appt.getId())
                .tokenNumber(appt.getTokenNumber())
                .doctorName(appt.getDoctorName())
                .qualification(appt.getDoctorQualification())
                .departmentName(appt.getDepartment())
                .activeQueueLength(appt.getActiveQueueLength());

        if (finalBilling != null) {
            builder.billingId(finalBilling.getId())
                    .invoiceNumber(finalBilling.getInvoiceNumber())
                    .totalAmount(finalBilling.getTotalAmount())
                    .paidAmount(finalBilling.getPaidAmount())
                    .balanceAmount(finalBilling.getBalanceAmount())
                    .paymentStatus(finalBilling.getPaymentStatus());
        }

        if (registration != null) {
            builder.registrationId(registration.getId())
                    .casePaperExpiresAt(registration.getExpiresAt());
        }

        return builder.build();
    }

    private BookingContextResponse.CasePaperStatus buildCasePaperStatus(
            Optional<PatientRegistration> registration) {

        if (registration.isEmpty()) {
            return BookingContextResponse.CasePaperStatus.builder()
                    .valid(false)
                    .remainingDays(-1)
                    .expiringSoon(false)
                    .build();
        }

        PatientRegistration reg = registration.get();
        LocalDateTime now = LocalDateTime.now();

        if (reg.isExpired()) {
            return BookingContextResponse.CasePaperStatus.builder()
                    .valid(false)
                    .expiresAt(reg.getExpiresAt())
                    .registrationId(reg.getId())
                    .remainingDays(-1)
                    .expiringSoon(false)
                    .build();
        }

        long remainingDays = ChronoUnit.DAYS.between(now, reg.getExpiresAt());
        boolean expiringSoon = remainingDays <= 7;

        return BookingContextResponse.CasePaperStatus.builder()
                .valid(true)
                .expiresAt(reg.getExpiresAt())
                .registrationId(reg.getId())
                .remainingDays((int) remainingDays)
                .expiringSoon(expiringSoon)
                .build();
    }
}
