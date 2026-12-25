package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.PatientRequest;
import com.curamatrix.hsm.dto.response.DuplicateCheckResponse;
import com.curamatrix.hsm.dto.response.PatientResponse;
import com.curamatrix.hsm.dto.response.PatientSummaryResponse;
import com.curamatrix.hsm.dto.response.PatientVisitHistoryResponse;
import com.curamatrix.hsm.entity.Patient;
import com.curamatrix.hsm.entity.PatientRegistration;
import com.curamatrix.hsm.entity.Tenant;
import com.curamatrix.hsm.entity.InsurancePolicy;
import com.curamatrix.hsm.entity.PayerMaster;
import com.curamatrix.hsm.dto.request.InsurancePolicyRequest;
import com.curamatrix.hsm.dto.response.InsurancePolicyResponse;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.enums.SubscriptionPlan;
import com.curamatrix.hsm.enums.AppointmentStatus;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.QuotaExceededException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.entity.Appointment;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PatientService {

    private final PatientRepository patientRepository;
    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final AppointmentRepository appointmentRepository;
    private final DoctorRepository doctorRepository;
    private final PatientRegistrationRepository patientRegistrationRepository;
    private final WalkInTokenSequenceRepository tokenSequenceRepository;
    private final DoctorAvailabilityService doctorAvailabilityService;
    private final PayerMasterRepository payerMasterRepository;
    private final PatientFinancialAccountRepository patientFinancialAccountRepository;
    private final com.curamatrix.hsm.repository.BillingRepository billingRepository;
    private final QueueEventService queueEventService;

    @Transactional
    public PatientResponse registerPatient(PatientRequest request) {
        String currentUserEmail = SecurityContextHolder.getContext().getAuthentication().getName();
        User registeredBy = userRepository.findByEmail(currentUserEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", currentUserEmail));

        Long tenantId = registeredBy.getTenantId();
        if (tenantId == null) {
            tenantId = TenantContext.getTenantId();
        }
        final Long effectiveTenantId = tenantId;

        // ─── Quota enforcement: check patient limit ────────────────
        if (effectiveTenantId != null) {
            Tenant tenant = tenantRepository.findById(effectiveTenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Tenant", "id", effectiveTenantId));

            SubscriptionPlan plan = SubscriptionPlan.valueOf(tenant.getSubscriptionPlan());
            if (!plan.isUnlimited("patients")) {
                long currentPatients = patientRepository.countByTenantId(effectiveTenantId);
                if (currentPatients >= tenant.getMaxPatients()) {
                    throw new QuotaExceededException(
                            "Patient registration limit reached. Your plan allows a maximum of " +
                            tenant.getMaxPatients() + " patients. " +
                            "Please upgrade your subscription to register more patients.");
                }
            }
        }

        // ─── Duplicate detection handled via explicit /check-duplicate API ─
        // We removed the strict exception here to allow receptionists to manually bypass 
        // the warning if they confirm it is a different person.

        // Generate human-readable patient code before saving
        // Format: P{YY}T{tenantId}{4-digit-sequence} or P{YY}{4-digit-sequence} guaranteed unique globally
        String yy = String.valueOf(java.time.Year.now().getValue()).substring(2); // "26"
        long count = patientRepository.countByTenantId(effectiveTenantId != null ? effectiveTenantId : 0L) + 1;
        String prefix = (effectiveTenantId != null && effectiveTenantId > 1)
                ? String.format("P%sT%d-", yy, effectiveTenantId)
                : ("P" + yy);
        String patientCode = prefix + String.format("%04d", count);
        long offset = 1;
        while (patientRepository.existsByPatientCode(patientCode)) {
            patientCode = prefix + String.format("%04d", count + offset);
            offset++;
        }

        Patient patient = Patient.builder()
                .firstName(request.getFirstName())
                .lastName(request.getLastName())
                .dateOfBirth(request.getDateOfBirth())
                .gender(request.getGender())
                .phone(request.getPhone())
                .email(request.getEmail())
                .address(request.getAddress())
                .bloodGroup(request.getBloodGroup())
                .emergencyContactName(request.getEmergencyContactName())
                .emergencyContactPhone(request.getEmergencyContactPhone())
                .guardianName(request.getGuardianName())
                .allergies(request.getAllergies())
                .medicalHistory(request.getMedicalHistory())
                .insuranceProvider(request.getInsuranceProvider())
                .insurancePolicyNumber(request.getInsurancePolicyNumber())
                .registeredBy(registeredBy)
                .patientCode(patientCode)
                .build();
                
        if (request.getInsuranceDetails() != null) {
            InsurancePolicyRequest insReq = request.getInsuranceDetails();
            PayerMaster payer = null;
            if (insReq.getPayerId() != null) {
                payer = payerMasterRepository.findById(insReq.getPayerId()).orElse(null);
            }
            InsurancePolicy policy = InsurancePolicy.builder()
                    .patient(patient)
                    .payer(payer)
                    .policyNumber(insReq.getPolicyNumber())
                    .memberId(insReq.getMemberId())
                    .sumInsured(insReq.getSumInsured())
                    .roomRentLimit(insReq.getRoomRentLimit())
                    .copayPct(insReq.getCopayPct())
                    .validFrom(insReq.getValidFrom())
                    .validTo(insReq.getValidTo())
                    .policyType(insReq.getPolicyType())
                    .build();
            policy.setTenantId(effectiveTenantId);
            patient.getInsurancePolicies().add(policy);
        }

        patient.setTenantId(effectiveTenantId);
        patient = patientRepository.saveAndFlush(patient);
        log.info("Patient registered: {} {} [{}]", patient.getFirstName(), patient.getLastName(), patient.getPatientCode());

        return mapToResponse(patient, true);
    }

    @Transactional(readOnly = true)
    public Page<PatientResponse> searchPatients(String search, String gender, String bloodGroup,
                                                LocalDate fromDate, LocalDate toDate, Pageable pageable) {
        Long tenantId = TenantContext.getTenantId();
        String q = (search != null && search.trim().length() >= 2) ? search.trim() : null;

        Page<Patient> patientPage;

        // Resolve authenticated user & verify if they have an active Doctor profile
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        Optional<User> userOpt = userRepository.findByEmail(email);
        Long doctorId = null;
        if (userOpt.isPresent()) {
            User user = userOpt.get();
            Optional<com.curamatrix.hsm.entity.Doctor> doctorOpt = doctorRepository.findByUserId(user.getId());
            if (doctorOpt.isPresent()) {
                doctorId = doctorOpt.get().getId();
            }
        }

        boolean hasDateFilter = (fromDate != null || toDate != null);
        LocalDate effectiveFrom = fromDate != null ? fromDate : LocalDate.of(1900, 1, 1);
        LocalDate effectiveTo = toDate != null ? toDate : LocalDate.of(2100, 12, 31);

        if (doctorId != null) {
            // Find patients who have had appointments with this specific doctor
            List<Long> doctorPatientIds = appointmentRepository.findDistinctPatientsByDoctor(doctorId, tenantId)
                    .stream().map(Patient::getId).toList();
            if (doctorPatientIds.isEmpty()) {
                return Page.empty(pageable);
            }
            if (hasDateFilter) {
                List<Long> visitedIds = appointmentRepository
                        .findDistinctPatientIdsByVisitDateRange(tenantId, effectiveFrom, effectiveTo);
                List<Long> finalIds = new java.util.ArrayList<>(visitedIds);
                finalIds.retainAll(doctorPatientIds);
                if (finalIds.isEmpty()) {
                    return Page.empty(pageable);
                }
                patientPage = patientRepository.searchWithVisitFilter(q, gender, bloodGroup, tenantId, finalIds, pageable);
            } else {
                patientPage = patientRepository.searchWithVisitFilter(q, gender, bloodGroup, tenantId, doctorPatientIds, pageable);
            }
        } else {
            if (hasDateFilter) {
                // Date-range mode: first get the patient IDs who visited in range, then filter
                List<Long> visitedIds = appointmentRepository
                        .findDistinctPatientIdsByVisitDateRange(tenantId, effectiveFrom, effectiveTo);
                if (visitedIds.isEmpty()) {
                    return org.springframework.data.domain.Page.empty(pageable);
                }
                patientPage = patientRepository.searchWithVisitFilter(q, gender, bloodGroup, tenantId, visitedIds, pageable);
            } else if (q == null && gender == null && bloodGroup == null) {
                patientPage = patientRepository.findByTenantId(tenantId, pageable);
            } else {
                patientPage = patientRepository.searchWithFilters(q, gender, bloodGroup, tenantId, pageable);
            }
        }

        // Enrich with last visit date in a single batch query
        List<Long> pageIds = patientPage.getContent().stream().map(Patient::getId).toList();
        java.util.Map<Long, LocalDate> lastVisitMap = new java.util.HashMap<>();
        if (!pageIds.isEmpty()) {
            appointmentRepository.findLastVisitDatesByPatientIds(pageIds, tenantId)
                    .forEach(row -> {
                        Long pid = ((Number) row[0]).longValue();
                        LocalDate d = null;
                        if (row[1] instanceof java.sql.Date) d = ((java.sql.Date) row[1]).toLocalDate();
                        else if (row[1] instanceof LocalDate) d = (LocalDate) row[1];
                        if (d != null) lastVisitMap.put(pid, d);
                    });
        }

        return patientPage.map(p -> {
            PatientResponse resp = mapToResponse(p);
            resp.setLastVisitDate(lastVisitMap.get(p.getId()));
            return resp;
        });
    }

    @Transactional(readOnly = true)
    public PatientResponse getPatientById(Long id) {
        Patient patient = patientRepository.findByIdAndTenantId(id, TenantContext.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", id));
        return mapToResponse(patient);
    }

    @Transactional
    public PatientResponse updatePatient(Long id, PatientRequest request) {
        Patient patient = patientRepository.findByIdAndTenantId(id, TenantContext.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", id));

        patient.setFirstName(request.getFirstName());
        patient.setLastName(request.getLastName());
        patient.setDateOfBirth(request.getDateOfBirth());
        patient.setGender(request.getGender());
        patient.setPhone(request.getPhone());
        patient.setEmail(request.getEmail());
        patient.setAddress(request.getAddress());
        patient.setBloodGroup(request.getBloodGroup());
        patient.setEmergencyContactName(request.getEmergencyContactName());
        patient.setEmergencyContactPhone(request.getEmergencyContactPhone());
        patient.setGuardianName(request.getGuardianName());
        patient.setAllergies(request.getAllergies());
        patient.setMedicalHistory(request.getMedicalHistory());
        patient.setInsuranceProvider(request.getInsuranceProvider());
        patient.setInsurancePolicyNumber(request.getInsurancePolicyNumber());

        if (request.getInsuranceDetails() != null) {
            InsurancePolicyRequest insReq = request.getInsuranceDetails();
            PayerMaster payer = null;
            if (insReq.getPayerId() != null) {
                payer = payerMasterRepository.findById(insReq.getPayerId()).orElse(null);
            }
            // For simplicity, we just add the new policy. In a full implementation we might update or deactivate old ones.
            InsurancePolicy policy = InsurancePolicy.builder()
                    .patient(patient)
                    .payer(payer)
                    .policyNumber(insReq.getPolicyNumber())
                    .memberId(insReq.getMemberId())
                    .sumInsured(insReq.getSumInsured())
                    .roomRentLimit(insReq.getRoomRentLimit())
                    .copayPct(insReq.getCopayPct())
                    .validFrom(insReq.getValidFrom())
                    .validTo(insReq.getValidTo())
                    .policyType(insReq.getPolicyType())
                    .build();
            policy.setTenantId(TenantContext.getTenantId());
            
            // clear old policies or just add? 
            // since one patient typically has one active, we can clear to update if it exists.
            patient.getInsurancePolicies().clear();
            patient.getInsurancePolicies().add(policy);
        }

        patient = patientRepository.save(patient);
        log.info("Patient updated: {}", id);

        return mapToResponse(patient);
    }

    @Transactional
    public PatientResponse checkInPatient(Long id) {
        Patient patient = patientRepository.findByIdAndTenantId(id, TenantContext.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", id));
        patient.setCheckedIn(true);
        // Usually checkedOut is reset when checked in for a new visit
        patient.setCheckedOut(false);
        patient = patientRepository.save(patient);
        log.info("Patient checked in: {}", id);

        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));

        Long tenantId = patient.getTenantId() != null ? patient.getTenantId() : TenantContext.getTenantId();

        // Check if user is linked to a doctor profile
        com.curamatrix.hsm.entity.Doctor doctor = doctorRepository.findByUserId(user.getId())
                .or(() -> doctorRepository.findById(user.getId()))
                .orElse(null);

        // Fetch existing appointments for this patient today
        List<Appointment> existingToday = appointmentRepository.findByPatientIdAndAppointmentDate(
                id, java.time.LocalDate.now()
        );

        Long activeAppointmentId = null;

        if (doctor != null) {
            Appointment targetAppt = null;
            // 1. If patient already has an appointment with this doctor today,
            // reuse that same appointment and token and advance to IN_PROGRESS!
            for (Appointment existing : existingToday) {
                if (existing.getDoctor() != null && existing.getDoctor().getId().equals(doctor.getId())
                        && existing.getStatus() != com.curamatrix.hsm.enums.AppointmentStatus.CANCELLED) {
                    existing.setStatus(com.curamatrix.hsm.enums.AppointmentStatus.IN_PROGRESS);
                    if (existing.getConsultationStart() == null) {
                        existing.setConsultationStart(java.time.LocalDateTime.now());
                    }
                    existing.setReassignNeeded(false);
                    targetAppt = appointmentRepository.save(existing);
                    log.info("Reusing existing appointment {} (Token {}) and advancing to IN_PROGRESS for patient {}", 
                            targetAppt.getId(), targetAppt.getTokenNumber(), id);
                    break;
                }
            }

            // 1b. If the patient has ANY existing appointment today with another doctor, reassign and reuse it
            if (targetAppt == null) {
                for (Appointment existing : existingToday) {
                    if (existing.getStatus() != com.curamatrix.hsm.enums.AppointmentStatus.CANCELLED) {
                        existing.setDoctor(doctor);
                        existing.setStatus(com.curamatrix.hsm.enums.AppointmentStatus.IN_PROGRESS);
                        if (existing.getConsultationStart() == null) {
                            existing.setConsultationStart(java.time.LocalDateTime.now());
                        }
                        existing.setReassignNeeded(false);
                        targetAppt = appointmentRepository.save(existing);
                        log.info("Reassigned existing appointment {} (Token {}) to doctor {} for patient {}", 
                                targetAppt.getId(), targetAppt.getTokenNumber(), doctor.getId(), id);
                        break;
                    }
                }
            }

            // 2. Only if the patient has NO appointment at all today, create a new walk-in appointment and atomically allocate token
            if (targetAppt == null) {
                java.time.LocalDate today = java.time.LocalDate.now();
                tokenSequenceRepository.initIfAbsent(today, tenantId, doctor.getId());
                com.curamatrix.hsm.entity.WalkInTokenSequence seq = tokenSequenceRepository
                        .findForUpdate(today, tenantId, doctor.getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "Failed to lock walk-in token sequence for doctor " + doctor.getId()));
                int nextToken = (seq.getLastToken() == null ? 0 : seq.getLastToken()) + 1;
                seq.setLastToken(nextToken);
                seq.setCounter(nextToken);
                tokenSequenceRepository.save(seq);

                Appointment newAppt = Appointment.builder()
                        .patient(patient)
                        .doctor(doctor)
                        .bookedBy(user)
                        .appointmentDate(java.time.LocalDate.now())
                        .appointmentTime(java.time.LocalTime.now())
                        .type(com.curamatrix.hsm.enums.AppointmentType.WALK_IN)
                        .status(com.curamatrix.hsm.enums.AppointmentStatus.IN_PROGRESS)
                        .tokenNumber(nextToken)
                        .consultationStart(java.time.LocalDateTime.now())
                        .reassignNeeded(false)
                        .build();
                newAppt.setTenantId(tenantId);
                targetAppt = appointmentRepository.save(newAppt);
                log.info("Created new IN_PROGRESS appointment {} for patient {}", targetAppt.getId(), id);
            }

            activeAppointmentId = targetAppt.getId();

            try {
                com.curamatrix.hsm.dto.request.DoctorStatusUpdateRequest statusReq = 
                        new com.curamatrix.hsm.dto.request.DoctorStatusUpdateRequest();
                statusReq.setStatus(com.curamatrix.hsm.enums.DoctorStatus.AVAILABLE);
                doctorAvailabilityService.updateStatus(doctor.getId(), statusReq);
            } catch (Exception e) {
                log.warn("Could not update doctor status on patient checkin: {}", e.getMessage());
            }

            try {
                queueEventService.broadcastQueueUpdate(tenantId, doctor.getId());
            } catch (Exception e) {
                log.warn("SSE broadcast failed after check-in for patient {}: {}", id, e.getMessage());
            }
        } else {
            // Receptionist or Admin check-in: mark first BOOKED appointment as CHECKED_IN
            for (Appointment existing : existingToday) {
                if (existing.getStatus() == com.curamatrix.hsm.enums.AppointmentStatus.BOOKED) {
                    existing.setStatus(com.curamatrix.hsm.enums.AppointmentStatus.CHECKED_IN);
                    existing.setCheckedInAt(java.time.LocalDateTime.now());
                    appointmentRepository.save(existing);
                    activeAppointmentId = existing.getId();
                    break;
                } else if (existing.getStatus() == com.curamatrix.hsm.enums.AppointmentStatus.CHECKED_IN) {
                    activeAppointmentId = existing.getId();
                    break;
                }
            }
        }

        PatientResponse resp = mapToResponse(patient);
        resp.setActiveAppointmentId(activeAppointmentId);
        return resp;
    }

    @Transactional
    public PatientResponse checkOutPatient(Long id) {
        Patient patient = patientRepository.findByIdAndTenantId(id, TenantContext.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", id));
        
        // Fulfill user request: checkin should be false
        patient.setCheckedIn(false);
        patient.setCheckedOut(true);
        patient = patientRepository.save(patient);

        // Also complete any IN_PROGRESS appointments for this patient
        List<Appointment> inProgressAppts = appointmentRepository.findByPatientIdAndStatus(
                id, AppointmentStatus.IN_PROGRESS
        );

        for (Appointment appt : inProgressAppts) {
            appt.setStatus(AppointmentStatus.COMPLETED);
            appt.setConsultationEnd(java.time.LocalDateTime.now());
            appointmentRepository.save(appt);
            
            // Revert doctor status to ON_DUTY if this was their last IN_PROGRESS appointment
            try {
                Long remainingInProgress = appointmentRepository.countOtherInProgressByDoctor(
                        appt.getDoctor().getId(), LocalDate.now(), appt.getTenantId(), appt.getId());
                if (remainingInProgress == 0) {
                    com.curamatrix.hsm.dto.request.DoctorStatusUpdateRequest statusReq = 
                            new com.curamatrix.hsm.dto.request.DoctorStatusUpdateRequest();
                    statusReq.setStatus(com.curamatrix.hsm.enums.DoctorStatus.AVAILABLE);
                    doctorAvailabilityService.updateStatus(appt.getDoctor().getId(), statusReq);
                }
            } catch (Exception e) {
                log.warn("Could not revert doctor status on checkout: {}", e.getMessage());
            }
        }

        log.info("Patient checked out and {} active appointments completed: {}", inProgressAppts.size(), id);

        // Best-effort SSE broadcast for each affected doctor — must not roll back the clinical operation
        inProgressAppts.stream()
                .map(a -> a.getDoctor().getId())
                .distinct()
                .forEach(doctorId -> {
                    try {
                        queueEventService.broadcastQueueUpdate(TenantContext.getTenantId(), doctorId);
                    } catch (Exception e) {
                        log.warn("SSE broadcast failed after check-out for patient {}: {}", id, e.getMessage());
                    }
                });

        return mapToResponse(patient);
    }

    @Transactional(readOnly = true)
    public PatientVisitHistoryResponse getVisitHistory(Long patientId) {
        Long tenantId = TenantContext.getTenantId();
        patientRepository.findByIdAndTenantId(patientId, TenantContext.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));
        // findVisitSummaryByPatient returns List<Object[]> — get the first row
        java.util.List<Object[]> rows = appointmentRepository.findVisitSummaryByPatient(patientId, tenantId);
        long totalVisits = 0L;
        LocalDate lastVisit = null;
        if (rows != null && !rows.isEmpty()) {
            Object[] row = rows.get(0);
            totalVisits = row[0] != null ? ((Number) row[0]).longValue() : 0L;
            if (row[1] != null) {
                if (row[1] instanceof java.sql.Date) {
                    lastVisit = ((java.sql.Date) row[1]).toLocalDate();
                } else if (row[1] instanceof LocalDate) {
                    lastVisit = (LocalDate) row[1];
                }
            }
        }
        return PatientVisitHistoryResponse.builder()
                .patientId(patientId).totalVisits(totalVisits).lastVisitDate(lastVisit).build();
    }

    /**
     * Search patients by name / phone / patientCode and enrich each result with
     * inline case paper status, last visit context, and outstanding balance in 4 batched queries.
     * Used by GET /api/patients/search?q= (reception desk search bar).
     */
    @Transactional(readOnly = true)
    public List<PatientSummaryResponse> searchPatientsWithCasePaper(String q, Long tenantId) {
        if (q == null || q.trim().length() < 2) {
            return new ArrayList<>();
        }
        List<Patient> patients = patientRepository
                .searchByTenant(q.trim(), tenantId, PageRequest.of(0, 20))
                .getContent();
        if (patients.isEmpty()) {
            return new ArrayList<>();
        }

        List<Long> patientIds = patients.stream().map(Patient::getId).toList();
        LocalDateTime now = LocalDateTime.now();

        // Batch Query 1: Latest active registration per patient
        java.util.Map<Long, PatientRegistration> latestRegByPatient = new java.util.HashMap<>();
        patientRegistrationRepository.findActiveByPatientIdsAndTenantId(patientIds, tenantId)
                .forEach(reg -> latestRegByPatient.putIfAbsent(reg.getPatient().getId(), reg));

        // Batch Query 2: Latest appointment (with doctor/user/department fetched) per patient
        java.util.Map<Long, com.curamatrix.hsm.entity.Appointment> latestApptByPatient = new java.util.HashMap<>();
        appointmentRepository.findRecentAppointmentsByPatientIds(patientIds, tenantId)
                .forEach(appt -> latestApptByPatient.putIfAbsent(appt.getPatient().getId(), appt));

        // Batch Query 3: Outstanding billing balance per patient
        java.util.Map<Long, java.math.BigDecimal> outstandingByPatient = new java.util.HashMap<>();
        billingRepository.findOutstandingBalancesByPatientIds(patientIds, tenantId)
                .forEach(row -> outstandingByPatient.put(
                        ((Number) row[0]).longValue(),
                        row[1] != null ? (java.math.BigDecimal) row[1] : java.math.BigDecimal.ZERO));

        List<PatientSummaryResponse> results = new ArrayList<>(patients.size());
        for (Patient p : patients) {
            PatientRegistration reg = latestRegByPatient.get(p.getId());
            PatientSummaryResponse.CasePaperSummary casePaper;
            if (reg == null) {
                casePaper = PatientSummaryResponse.CasePaperSummary.builder()
                        .valid(false).remainingDays(-1).expiringSoon(false).build();
            } else {
                boolean valid = !reg.isExpired();
                long remaining = valid ? ChronoUnit.DAYS.between(now, reg.getExpiresAt()) : -1;
                casePaper = PatientSummaryResponse.CasePaperSummary.builder()
                        .valid(valid)
                        .expiresAt(reg.getExpiresAt())
                        .remainingDays(remaining)
                        .expiringSoon(valid && remaining <= 5)
                        .build();
            }

            LocalDate lastVisitDate = null;
            Long lastDoctorId = null;
            String lastDoctorName = null;
            Long lastDeptId = null;
            String lastDeptName = null;
            Long daysSinceLastVisit = null;
            Boolean withinFollowUpWindow = null;

            com.curamatrix.hsm.entity.Appointment appt = latestApptByPatient.get(p.getId());
            if (appt != null) {
                lastVisitDate = appt.getAppointmentDate();
                if (lastVisitDate != null) {
                    daysSinceLastVisit = ChronoUnit.DAYS.between(lastVisitDate, now.toLocalDate());
                    withinFollowUpWindow = daysSinceLastVisit <= 14;
                }
                if (appt.getDoctor() != null) {
                    lastDoctorId = appt.getDoctor().getId();
                    if (appt.getDoctor().getUser() != null) {
                        lastDoctorName = appt.getDoctor().getUser().getFullName();
                    }
                    if (appt.getDoctor().getDepartment() != null) {
                        lastDeptId = appt.getDoctor().getDepartment().getId();
                        lastDeptName = appt.getDoctor().getDepartment().getName();
                    }
                }
            }

            java.math.BigDecimal liveOutstanding = outstandingByPatient.getOrDefault(p.getId(), java.math.BigDecimal.ZERO);

            results.add(PatientSummaryResponse.builder()
                    .id(p.getId())
                    .patientCode(p.getPatientCode())
                    .firstName(p.getFirstName())
                    .lastName(p.getLastName())
                    .phone(p.getPhone())
                    .dateOfBirth(p.getDateOfBirth() != null ? p.getDateOfBirth().toString() : null)
                    .gender(p.getGender() != null ? p.getGender().name() : null)
                    .lastVisitDate(lastVisitDate)
                    .lastDoctorId(lastDoctorId)
                    .lastDoctorName(lastDoctorName)
                    .lastDepartmentId(lastDeptId)
                    .lastDepartmentName(lastDeptName)
                    .daysSinceLastVisit(daysSinceLastVisit)
                    .withinFollowUpWindow(withinFollowUpWindow)
                    .casePaper(casePaper)
                    .financialStatus(liveOutstanding.compareTo(java.math.BigDecimal.ZERO) <= 0
                            ? com.curamatrix.hsm.enums.FinancialStatus.FULLY_PAID.name()
                            : com.curamatrix.hsm.enums.FinancialStatus.REGISTERED_UNPAID.name())
                    .currentOutstanding(liveOutstanding)
                    .build());
        }
        return results;
    }

    @Transactional(readOnly = true)
    public DuplicateCheckResponse checkDuplicate(PatientRequest request) {
        Long tenantId = TenantContext.getTenantId();

        if (request.getPhone() == null || request.getPhone().isBlank()) {
            return DuplicateCheckResponse.builder().exists(false).build();
        }

        // Check by phone number only — the receptionist verifies other details orally
        List<Patient> duplicates = patientRepository.findByPhoneAndTenantId(
                request.getPhone().trim(), tenantId);

        if (duplicates.isEmpty()) {
            return DuplicateCheckResponse.builder().exists(false).build();
        }

        // Return ALL patients with this phone number so receptionist can verify
        List<PatientResponse> patientResponses = duplicates.stream()
                .map(patient -> {
                    Optional<com.curamatrix.hsm.entity.PatientRegistration> reg =
                            patientRegistrationRepository.findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(
                                    patient.getId(), tenantId);
                    
                    boolean isValid = reg.isPresent() && !reg.get().isExpired();
                    java.time.LocalDateTime expiresAt = reg.map(com.curamatrix.hsm.entity.PatientRegistration::getExpiresAt).orElse(null);
                    
                    PatientResponse response = mapToResponse(patient);
                    // Add case paper validity info to each patient
                    response.setCasePaperValid(isValid);
                    response.setCasePaperExpiresAt(expiresAt != null ? expiresAt.toString() : null);
                    return response;
                })
                .toList();

        // For backward compatibility, set isCasePaperValid based on the most recent patient
        Patient mostRecent = duplicates.get(0);
        Optional<com.curamatrix.hsm.entity.PatientRegistration> mostRecentReg =
                patientRegistrationRepository.findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(
                        mostRecent.getId(), tenantId);
        boolean isValid = mostRecentReg.isPresent() && !mostRecentReg.get().isExpired();
        java.time.LocalDateTime expiresAt = mostRecentReg.map(com.curamatrix.hsm.entity.PatientRegistration::getExpiresAt).orElse(null);

        return DuplicateCheckResponse.builder()
                .exists(true)
                .patients(patientResponses)
                .isCasePaperValid(isValid)
                .expiresAt(expiresAt != null ? expiresAt.toString() : null)
                .build();
    }

    private PatientResponse mapToResponse(Patient patient) {
        return mapToResponse(patient, false);
    }

    private PatientResponse mapToResponse(Patient patient, boolean isNewPatient) {
        PatientResponse resp = PatientResponse.builder()
                .id(patient.getId())
                .patientCode(patient.getPatientCode())
                .firstName(patient.getFirstName())
                .lastName(patient.getLastName())
                .dateOfBirth(patient.getDateOfBirth())
                .gender(patient.getGender())
                .phone(patient.getPhone())
                .email(patient.getEmail())
                .address(patient.getAddress())
                .bloodGroup(patient.getBloodGroup())
                .emergencyContactName(patient.getEmergencyContactName())
                .emergencyContactPhone(patient.getEmergencyContactPhone())
                .guardianName(patient.getGuardianName())
                .allergies(patient.getAllergies())
                .medicalHistory(patient.getMedicalHistory())
                .registeredAt(patient.getRegisteredAt())
                .checkedIn(patient.getCheckedIn())
                .checkedOut(patient.getCheckedOut())
                .insuranceProvider(patient.getInsuranceProvider())
                .insurancePolicyNumber(patient.getInsurancePolicyNumber())
                .insurancePolicies(
                    patient.getInsurancePolicies() != null
                        ? patient.getInsurancePolicies().stream().map(ip -> InsurancePolicyResponse.builder()
                            .id(ip.getId())
                            .payerId(ip.getPayer() != null ? ip.getPayer().getId() : null)
                            .insurerName(ip.getPayer() != null ? ip.getPayer().getInsurerName() : null)
                            .tpaName(ip.getPayer() != null ? ip.getPayer().getTpaName() : null)
                            .policyNumber(ip.getPolicyNumber())
                            .memberId(ip.getMemberId())
                            .sumInsured(ip.getSumInsured())
                            .roomRentLimit(ip.getRoomRentLimit())
                            .copayPct(ip.getCopayPct())
                            .validFrom(ip.getValidFrom())
                            .validTo(ip.getValidTo())
                            .policyType(ip.getPolicyType())
                            .build()
                        ).toList()
                        : java.util.Collections.emptyList()
                )
                .build();

        if (isNewPatient || patient.getId() == null) {
            resp.setFinancialStatus(com.curamatrix.hsm.enums.FinancialStatus.REGISTERED_UNPAID.name());
            resp.setCurrentOutstanding(java.math.BigDecimal.ZERO);
            return resp;
        }

        // Inject active appointment info for today's visits (Booked, Checked-In, or In-Progress)
        try {
            LocalDate today = LocalDate.now();
            java.util.List<com.curamatrix.hsm.entity.Appointment> todayAppts = appointmentRepository.findByPatientIdAndAppointmentDate(patient.getId(), today);
            if (todayAppts != null) {
                todayAppts.stream()
                    .filter(a -> a.getStatus() != AppointmentStatus.CANCELLED)
                    .sorted((a1, a2) -> {
                        int r1 = a1.getStatus() == AppointmentStatus.IN_PROGRESS ? 0 :
                                 a1.getStatus() == AppointmentStatus.RECALLED ? 1 :
                                 a1.getStatus() == AppointmentStatus.CHECKED_IN ? 2 :
                                 a1.getStatus() == AppointmentStatus.ON_HOLD ? 3 :
                                 a1.getStatus() == AppointmentStatus.BOOKED ? 4 :
                                 a1.getStatus() == AppointmentStatus.NO_SHOW ? 5 : 6;
                        int r2 = a2.getStatus() == AppointmentStatus.IN_PROGRESS ? 0 :
                                 a2.getStatus() == AppointmentStatus.RECALLED ? 1 :
                                 a2.getStatus() == AppointmentStatus.CHECKED_IN ? 2 :
                                 a2.getStatus() == AppointmentStatus.ON_HOLD ? 3 :
                                 a2.getStatus() == AppointmentStatus.BOOKED ? 4 :
                                 a2.getStatus() == AppointmentStatus.NO_SHOW ? 5 : 6;
                        return Integer.compare(r1, r2);
                    })
                    .findFirst()
                    .ifPresent(appt -> {
                        resp.setActiveAppointmentId(appt.getId());
                        resp.setActiveAppointmentStatus(appt.getStatus().name());
                        resp.setActiveTokenNumber(appt.getTokenNumber());
                        if (appt.getDoctor() != null && appt.getDoctor().getUser() != null) {
                            resp.setActiveAppointmentDoctorId(appt.getDoctor().getId());
                            resp.setActiveAppointmentDoctorName(appt.getDoctor().getUser().getFullName());
                        }
                    });
            }
        } catch (Exception e) {
            log.warn("Could not fetch active appointment for patient: {}", e.getMessage());
        }

        // Add financial status — compute live from billings for accuracy
        try {
            Long tenantId = com.curamatrix.hsm.context.TenantContext.getTenantId();
            if (tenantId == null) tenantId = patient.getTenantId();
            if (tenantId != null) {
                java.util.List<com.curamatrix.hsm.entity.Billing> bills = billingRepository.findAllByPatientIdAndTenantId(patient.getId(), tenantId);
                java.math.BigDecimal liveOutstanding = java.math.BigDecimal.ZERO;
                for (com.curamatrix.hsm.entity.Billing bill : bills) {
                    if (bill.getPaymentStatus() == com.curamatrix.hsm.enums.PaymentStatus.CANCELLED) continue;
                    if (bill.getPaymentStatus() == com.curamatrix.hsm.enums.PaymentStatus.PAID) continue;
                    // For PENDING or PARTIAL bills, compute actual remaining
                    java.math.BigDecimal net = bill.getNetAmount() != null ? bill.getNetAmount() : java.math.BigDecimal.ZERO;
                    java.math.BigDecimal paid = bill.getPaidAmount() != null ? bill.getPaidAmount() : java.math.BigDecimal.ZERO;
                    java.math.BigDecimal balance = net.subtract(paid);
                    if (balance.compareTo(java.math.BigDecimal.ZERO) > 0) {
                        liveOutstanding = liveOutstanding.add(balance);
                    }
                }
                resp.setCurrentOutstanding(liveOutstanding);
                if (liveOutstanding.compareTo(java.math.BigDecimal.ZERO) <= 0) {
                    resp.setFinancialStatus(com.curamatrix.hsm.enums.FinancialStatus.FULLY_PAID.name());
                } else {
                    resp.setFinancialStatus(com.curamatrix.hsm.enums.FinancialStatus.REGISTERED_UNPAID.name());
                }
            } else {
                resp.setFinancialStatus(com.curamatrix.hsm.enums.FinancialStatus.REGISTERED_UNPAID.name());
                resp.setCurrentOutstanding(java.math.BigDecimal.ZERO);
            }
        } catch (Exception e) {
            log.warn("Could not compute financial status for patient: {}", e.getMessage());
            resp.setFinancialStatus(com.curamatrix.hsm.enums.FinancialStatus.REGISTERED_UNPAID.name());
            resp.setCurrentOutstanding(java.math.BigDecimal.ZERO);
        }

        return resp;
    }
}