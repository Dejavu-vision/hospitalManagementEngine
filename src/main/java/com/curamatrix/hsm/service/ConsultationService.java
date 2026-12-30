package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.ConsultationSubmitRequest;
import com.curamatrix.hsm.dto.request.DoctorStatusUpdateRequest;
import com.curamatrix.hsm.dto.response.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.AppointmentStatus;
import com.curamatrix.hsm.enums.DoctorStatus;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConsultationService {

        private final AppointmentRepository appointmentRepository;
        private final DiagnosisRepository diagnosisRepository;
        private final PrescriptionRepository prescriptionRepository;
        private final DoctorRepository doctorRepository;
        private final UserRepository userRepository;
        private final MedicineRepository medicineRepository;
        private final DoctorAvailabilityService doctorAvailabilityService;
        private final TenantRepository tenantRepository;

        /**
         * Confirms patient arrival: validates CHECKED_IN status, transitions to
         * IN_PROGRESS,
         * sets consultationStart, and updates doctor status to IN_CONSULTATION.
         */
        @Transactional
        public AppointmentResponse confirmArrival(Long appointmentId) {
                Long tenantId = TenantContext.getTenantId();
                Doctor doctor = getAuthenticatedDoctor();

                Appointment appointment = appointmentRepository.findById(appointmentId)
                                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", appointmentId));

                // Tenant isolation
                if (!appointment.getTenantId().equals(tenantId)) {
                        throw new AccessDeniedException("Access denied");
                }

                // Doctor-assignment validation
                if (!appointment.getDoctor().getId().equals(doctor.getId())) {
                        throw new AccessDeniedException("Access denied. Appointment is not assigned to you.");
                }

                // Status validation
                if (appointment.getStatus() == AppointmentStatus.IN_PROGRESS) {
                        // Already in progress - idempotent return
                        return mapToAppointmentResponse(appointment);
                }
                if (appointment.getStatus() == AppointmentStatus.COMPLETED
                                || appointment.getStatus() == AppointmentStatus.CANCELLED) {
                        throw new InvalidStateTransitionException(
                                        "Cannot confirm arrival. Appointment status is "
                                                        + appointment.getStatus().name() + ".");
                }

                // Transition to IN_PROGRESS (supports CHECKED_IN, BOOKED, NO_SHOW, ON_HOLD,
                // RECALLED)
                appointment.setStatus(AppointmentStatus.IN_PROGRESS);
                if (appointment.getConsultationStart() == null) {
                        appointment.setConsultationStart(LocalDateTime.now());
                }
                appointment = appointmentRepository.save(appointment);

                // Update doctor status to AVAILABLE
                updateDoctorStatus(doctor.getId(), DoctorStatus.AVAILABLE);

                log.info("Arrival confirmed for appointment {} by doctor {}", appointmentId, doctor.getId());
                return mapToAppointmentResponse(appointment);
        }

        /**
         * Atomic consultation submission: creates/updates Diagnosis, creates
         * Prescriptions,
         * transitions appointment to COMPLETED, sets consultationEnd, and conditionally
         * resets doctor status to ON_DUTY.
         */
        @Transactional
        public ConsultationResponse submitConsultation(ConsultationSubmitRequest request) {
                Long tenantId = TenantContext.getTenantId();
                Doctor doctor = getAuthenticatedDoctor();

                Appointment appointment = appointmentRepository.findById(request.getAppointmentId())
                                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id",
                                                request.getAppointmentId()));

                // Tenant isolation
                if (!appointment.getTenantId().equals(tenantId)) {
                        throw new AccessDeniedException("Access denied");
                }

                // Doctor-assignment validation
                if (!appointment.getDoctor().getId().equals(doctor.getId())) {
                        throw new AccessDeniedException("Access denied. Appointment is not assigned to you.");
                }

                // Status validation — resilient to any active or pending states (CHECKED_IN,
                // ON_HOLD, NO_SHOW, BOOKED)
                if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
                        throw new InvalidStateTransitionException(
                                        "Cannot submit consultation. Appointment is CANCELLED.");
                }
                if (appointment.getStatus() != AppointmentStatus.IN_PROGRESS
                                && appointment.getStatus() != AppointmentStatus.COMPLETED) {
                        log.info("Auto-advancing appointment {} from {} to IN_PROGRESS on consultation submission",
                                        appointment.getId(), appointment.getStatus());
                        appointment.setStatus(AppointmentStatus.IN_PROGRESS);
                        if (appointment.getConsultationStart() == null) {
                                appointment.setConsultationStart(LocalDateTime.now());
                        }
                        appointment = appointmentRepository.save(appointment);
                }

                // Safe fallback for optional symptoms and diagnosis
                String symptoms = (request.getSymptoms() != null && !request.getSymptoms().trim().isEmpty())
                                ? request.getSymptoms().trim()
                                : "General Clinical Evaluation";
                String diagnosisText = (request.getDiagnosis() != null && !request.getDiagnosis().trim().isEmpty())
                                ? request.getDiagnosis().trim()
                                : "Under Evaluation";

                // Create or update Diagnosis (upsert — exactly one per appointment)
                Diagnosis diagnosis;
                boolean existingDiagnosis = diagnosisRepository.existsByAppointmentId(request.getAppointmentId());
                boolean wasCompletedBefore = appointment.getStatus() == AppointmentStatus.COMPLETED;
                if (existingDiagnosis) {
                        diagnosis = diagnosisRepository.findByAppointmentId(request.getAppointmentId())
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        "Diagnosis not found for appointment with id: "
                                                                        + request.getAppointmentId()));

                        // Protect historical records: lock amendments after 24 hours
                        if (wasCompletedBefore && diagnosis.getCreatedAt() != null
                                        && diagnosis.getCreatedAt().isBefore(LocalDateTime.now().minusHours(24))) {
                                throw new IllegalStateException(
                                                "This consultation is older than 24 hours and is locked. Please create a new follow-up consultation instead.");
                        }

                        int prevRxCount = diagnosis.getPrescriptions() != null ? diagnosis.getPrescriptions().size()
                                        : 0;
                        diagnosis.setSymptoms(symptoms);
                        diagnosis.setDiagnosis(diagnosisText);
                        diagnosis.setClinicalNotes(request.getClinicalNotes());
                        diagnosis.setSeverity(request.getSeverity());
                        diagnosis.setFollowUpDate(request.getFollowUpDate());
                        diagnosis.setTemperature(request.getTemperature());
                        diagnosis.setBloodPressure(request.getBloodPressure());
                        diagnosis.setWeight(request.getWeight());
                        diagnosis.setInvestigations(request.getInvestigations());
                        diagnosis.setQuickPicksJson(request.getQuickPicksJson());
                        if (wasCompletedBefore) {
                                diagnosis.setAmended(true);
                                diagnosis.setAmendedAt(LocalDateTime.now());
                                diagnosis.setAmendedBy(
                                                doctor.getUser() != null ? doctor.getUser().getFullName() : "Doctor");
                                diagnosis.setAmendmentReason(
                                                (request.getAmendmentReason() != null
                                                                && !request.getAmendmentReason().isBlank())
                                                                                ? request.getAmendmentReason().trim()
                                                                                : "Consultation amended after checkout");
                                log.info("AUDIT CONSULTATION_AMENDED appt={} diagnosis={} doctor={} prevRxCount={} newRxCount={} reason='{}'",
                                                appointment.getId(), diagnosis.getId(), diagnosis.getAmendedBy(),
                                                prevRxCount,
                                                request.getPrescriptions() != null ? request.getPrescriptions().size()
                                                                : 0,
                                                diagnosis.getAmendmentReason());
                        }
                        // Clear existing prescriptions for re-creation
                        diagnosis.getPrescriptions().clear();
                } else {
                        diagnosis = Diagnosis.builder()
                                        .appointment(appointment)
                                        .doctor(doctor)
                                        .symptoms(symptoms)
                                        .diagnosis(diagnosisText)
                                        .clinicalNotes(request.getClinicalNotes())
                                        .severity(request.getSeverity())
                                        .followUpDate(request.getFollowUpDate())
                                        .temperature(request.getTemperature())
                                        .bloodPressure(request.getBloodPressure())
                                        .weight(request.getWeight())
                                        .investigations(request.getInvestigations())
                                        .quickPicksJson(request.getQuickPicksJson())
                                        .build();
                }
                diagnosis = diagnosisRepository.save(diagnosis);

                // Create Prescriptions if provided
                List<Prescription> prescriptions = Collections.emptyList();
                if (request.getPrescriptions() != null && !request.getPrescriptions().isEmpty()) {
                        Diagnosis savedDiagnosis = diagnosis;
                        Long apptId = appointment.getId();
                        prescriptions = request.getPrescriptions().stream()
                                        .map(item -> {
                                                Medicine medicine = null;
                                                String customName = null;
                                                String customStrength = null;
                                                String customForm = null;
                                                if (Boolean.FALSE.equals(item.getDraftConfirmed())) {
                                                        throw new IllegalStateException(
                                                                        "Prescription draft item '" + (item
                                                                                        .getDictatedMedicineName() != null
                                                                                                        ? item.getDictatedMedicineName()
                                                                                                        : item.getCustomMedicineName())
                                                                                        + "' must be explicitly confirmed by the doctor before saving.");
                                                }
                                                if (item.getMedicineId() != null && item.getMedicineId() > 0) {
                                                        medicine = medicineRepository
                                                                        .findActiveByIdForTenant(item.getMedicineId(),
                                                                                        tenantId)
                                                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                                                        "Active medicine in this hospital's catalogue",
                                                                                        "id", item.getMedicineId()));
                                                } else if (item.getCustomMedicineName() != null
                                                                && !item.getCustomMedicineName().isBlank()) {
                                                        customName = item.getCustomMedicineName().trim();
                                                        customStrength = item.getCustomMedicineStrength() != null
                                                                        && !item.getCustomMedicineStrength().isBlank()
                                                                                        ? item.getCustomMedicineStrength()
                                                                                                        .trim()
                                                                                        : null;
                                                        customForm = item.getCustomMedicineForm() != null
                                                                        && !item.getCustomMedicineForm().isBlank()
                                                                                        ? item.getCustomMedicineForm()
                                                                                                        .trim()
                                                                                                        .toUpperCase()
                                                                                        : "TABLET";
                                                } else {
                                                        throw new IllegalArgumentException(
                                                                        "Either medicineId or customMedicineName is required.");
                                                }
                                                String dictatedName = item.getDictatedMedicineName() != null
                                                                && !item.getDictatedMedicineName().isBlank()
                                                                                ? item.getDictatedMedicineName().trim()
                                                                                : null;
                                                if (dictatedName != null) {
                                                        log.info("AUDIT RX_VERIFIED appt={} tenant={} dictated='{}' resolvedId={} resolvedName='{}' confirmed={}",
                                                                        apptId, tenantId, dictatedName,
                                                                        medicine != null ? medicine.getId() : null,
                                                                        medicine != null ? medicine.getName()
                                                                                        : customName,
                                                                        item.getDraftConfirmed());
                                                }
                                                return Prescription.builder()
                                                                .diagnosis(savedDiagnosis)
                                                                .medicine(medicine)
                                                                .customMedicineName(customName)
                                                                .customMedicineStrength(customStrength)
                                                                .customMedicineForm(customForm)
                                                                .dictatedMedicineName(dictatedName)
                                                                .draftConfirmed(item.getDraftConfirmed() == null
                                                                                ? Boolean.TRUE
                                                                                : item.getDraftConfirmed())
                                                                .dosage(item.getDosage())
                                                                .frequency(item.getFrequency())
                                                                .durationDays(item.getDurationDays())
                                                                .instructions(item.getInstructions())
                                                                .build();
                                        })
                                        .collect(Collectors.toList());
                        prescriptions = prescriptionRepository.saveAll(prescriptions);
                }

                // Transition appointment to COMPLETED (preserve original consultationEnd when
                // amending)
                appointment.setStatus(AppointmentStatus.COMPLETED);
                if (appointment.getConsultationEnd() == null) {
                        appointment.setConsultationEnd(LocalDateTime.now());
                }
                appointmentRepository.save(appointment);

                // Conditionally reset doctor status to AVAILABLE if no remaining IN_PROGRESS
                // appointments
                Long remainingInProgress = appointmentRepository.countOtherInProgressByDoctor(
                                doctor.getId(), LocalDate.now(), tenantId, appointment.getId());
                if (remainingInProgress == 0) {
                        updateDoctorStatus(doctor.getId(), DoctorStatus.AVAILABLE);
                }

                log.info("Consultation submitted for appointment {} by doctor {}", request.getAppointmentId(),
                                doctor.getId());

                return ConsultationResponse.builder()
                                .appointmentId(appointment.getId())
                                .appointmentStatus(AppointmentStatus.COMPLETED.name())
                                .diagnosis(mapToDiagnosisResponse(diagnosis))
                                .prescriptions(prescriptions.stream()
                                                .map(this::mapToPrescriptionResponse)
                                                .collect(Collectors.toList()))
                                .build();
        }

        /**
         * Retrieves consultation data for print preview: diagnosis + prescriptions +
         * patient/doctor info.
         * Only accessible for IN_PROGRESS or COMPLETED appointments.
         */
        @Transactional(readOnly = true)
        public PrintPreviewResponse getConsultationForPrint(Long appointmentId) {
                Long tenantId = TenantContext.getTenantId();

                Appointment appointment = appointmentRepository.findById(appointmentId)
                                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", appointmentId));

                // Tenant isolation
                if (!appointment.getTenantId().equals(tenantId)) {
                        throw new AccessDeniedException("Access denied");
                }

                // Status validation — only IN_PROGRESS or COMPLETED
                if (appointment.getStatus() != AppointmentStatus.IN_PROGRESS &&
                                appointment.getStatus() != AppointmentStatus.COMPLETED) {
                        throw new InvalidStateTransitionException(
                                        "Print preview is only available for IN_PROGRESS or COMPLETED appointments.");
                }

                Diagnosis diagnosis = diagnosisRepository.findByAppointmentId(appointmentId)
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                "No diagnosis found for appointment " + appointmentId));

                Patient patient = appointment.getPatient();
                Doctor doctor = appointment.getDoctor();

                List<PrescriptionResponse> prescriptionResponses = diagnosis.getPrescriptions().stream()
                                .map(this::mapToPrescriptionResponse)
                                .collect(Collectors.toList());

                Tenant tenant = tenantRepository.findById(tenantId).orElse(null);
                String hName = tenant != null && tenant.getHospitalName() != null ? tenant.getHospitalName()
                                : getTenantHospitalName();
                String hLogo = tenant != null ? tenant.getLogo() : null;
                String hSig = tenant != null ? tenant.getSignature() : null;
                String hAddr = tenant != null ? tenant.getAddress() : null;
                String hPhone = tenant != null ? tenant.getContactPhone() : null;
                String hEmail = tenant != null ? tenant.getContactEmail() : null;
                String docLicense = doctor.getLicenseNumber();

                Integer age = patient.getDateOfBirth() != null
                                ? Period.between(patient.getDateOfBirth(), LocalDate.now()).getYears()
                                : null;
                String gender = patient.getGender() != null ? patient.getGender().name() : null;
                String deptName = doctor.getDepartment() != null ? doctor.getDepartment().getName() : null;
                String visitType = appointment.getType() != null ? appointment.getType().name() : "OPD";
                LocalDate consultDate = appointment.getAppointmentDate() != null ? appointment.getAppointmentDate()
                                : LocalDate.now();
                String casePaperNum = "CP-" + consultDate.getYear() + "-" + patient.getId();

                return PrintPreviewResponse.builder()
                                .hospitalName(hName)
                                .hospitalLogo(hLogo)
                                .hospitalSignature(hSig)
                                .hospitalAddress(hAddr)
                                .hospitalPhone(hPhone)
                                .hospitalEmail(hEmail)
                                .doctorName(doctor.getUser().getFullName())
                                .doctorRegNo(docLicense)
                                .doctorSpecialization(deptName)
                                .departmentName(deptName)
                                .patientName(patient.getFirstName() + " " + patient.getLastName())
                                .patientCode(patient.getPatientCode())
                                .patientAge(age)
                                .patientGender(gender)
                                .patientPhone(patient.getPhone())
                                .patientAddress(patient.getAddress())
                                .patientBloodGroup(
                                                patient.getBloodGroup() != null ? patient.getBloodGroup().name() : null)
                                .emergencyContactName(patient.getEmergencyContactName())
                                .emergencyContactPhone(patient.getEmergencyContactPhone())
                                .allergies(patient.getAllergies())
                                .medicalHistory(patient.getMedicalHistory())
                                .tokenNumber(appointment.getTokenNumber())
                                .visitType(visitType)
                                .casePaperNumber(casePaperNum)
                                .validTill(consultDate.plusDays(30))
                                .consultationDate(consultDate)
                                .temperature(diagnosis.getTemperature())
                                .bloodPressure(diagnosis.getBloodPressure())
                                .weight(diagnosis.getWeight())
                                .symptoms(diagnosis.getSymptoms())
                                .investigations(diagnosis.getInvestigations())
                                .quickPicksJson(diagnosis.getQuickPicksJson())
                                .diagnosis(diagnosis.getDiagnosis())
                                .clinicalNotes(diagnosis.getClinicalNotes())
                                .severity(diagnosis.getSeverity())
                                .followUpDate(diagnosis.getFollowUpDate())
                                .prescriptions(prescriptionResponses)
                                .amended(Boolean.TRUE.equals(diagnosis.getAmended()))
                                .amendedAt(diagnosis.getAmendedAt() != null ? diagnosis.getAmendedAt().toString()
                                                : null)
                                .amendedBy(diagnosis.getAmendedBy())
                                .amendmentReason(diagnosis.getAmendmentReason())
                                .build();
        }

        /**
         * Returns today's BOOKED/CHECKED_IN/IN_PROGRESS appointments for the given
         * doctor,
         * ordered by queue position.
         */
        @Transactional(readOnly = true)
        public List<QueueEntryResponse> getDoctorQueue(Long doctorId) {
                Long tenantId = TenantContext.getTenantId();
                LocalDate today = LocalDate.now();

                // If doctor is offline, return empty queue
                DoctorAvailabilityResponse availability = doctorAvailabilityService.getAvailability(doctorId, today);
                if (availability != null && availability.getStatus() == DoctorStatus.OFFLINE) {
                        return Collections.emptyList();
                }

                List<Appointment> queue = appointmentRepository
                                .findTodayQueueByDoctorAndTenant(doctorId, today, tenantId);

                // Filter to only active statuses (BOOKED, CHECKED_IN, IN_PROGRESS)
                List<Appointment> activeQueue = queue.stream()
                                .filter(a -> a.getStatus() == AppointmentStatus.BOOKED ||
                                                a.getStatus() == AppointmentStatus.CHECKED_IN ||
                                                a.getStatus() == AppointmentStatus.IN_PROGRESS)
                                .collect(Collectors.toList());

                return activeQueue.stream()
                                .map(this::mapToQueueEntryResponse)
                                .collect(Collectors.toList());
        }

        /**
         * Returns all distinct patients who have ever had an appointment with this
         * doctor (tenant-scoped), with batch-loaded last visit dates and today's
         * active appointment (eliminating N+1 queries and cross-tenant/cross-doctor
         * leaks).
         */
        @Transactional(readOnly = true)
        public List<PatientResponse> getDoctorPatients(Long doctorId) {
                Long tenantId = TenantContext.getTenantId();
                List<Patient> patients = appointmentRepository.findDistinctPatientsByDoctor(doctorId, tenantId);

                // Batch-load last visit dates for all patients to avoid N+1 queries
                List<Long> patientIds = patients.stream().map(Patient::getId).collect(Collectors.toList());
                java.util.Map<Long, java.time.LocalDate> lastVisitMap = new java.util.HashMap<>();
                if (!patientIds.isEmpty()) {
                        appointmentRepository.findLastVisitDatesByPatientIds(patientIds, tenantId)
                                        .forEach(row -> {
                                                Long pid = ((Number) row[0]).longValue();
                                                if (row[1] != null) {
                                                        lastVisitMap.put(pid, (java.time.LocalDate) row[1]);
                                                }
                                        });
                }

                // Batch-load today's appointments AND all active/waiting appointments from
                // earlier dates
                // so waiting patients from previous days are never hidden or mislabeled as
                // "Past Visit".
                LocalDate today = LocalDate.now();
                Map<Long, Appointment> mergedById = new LinkedHashMap<>();
                appointmentRepository.findActiveByTenantUpToDate(today, tenantId)
                                .forEach(a -> mergedById.put(a.getId(), a));
                appointmentRepository.findAllByDateAndTenant(today, tenantId)
                                .forEach(a -> mergedById.putIfAbsent(a.getId(), a));

                java.util.Map<Long, List<Appointment>> activeAndTodayByPatient = mergedById.values().stream()
                                .filter(a -> a.getPatient() != null)
                                .collect(Collectors.groupingBy(a -> a.getPatient().getId()));

                return patients.stream()
                                .map(p -> {
                                        PatientResponse resp = mapToPatientResponse(p,
                                                        activeAndTodayByPatient.get(p.getId()), doctorId);
                                        resp.setLastVisitDate(lastVisitMap.get(p.getId()));
                                        return resp;
                                })
                                .collect(Collectors.toList());
        }

        // ─── Helper Methods ────────────────────────────────────────────

        /**
         * Resolves the authenticated doctor from the SecurityContext.
         */
        public Doctor getAuthenticatedDoctor() {
                String email = SecurityContextHolder.getContext().getAuthentication().getName();
                User user = userRepository.findByEmail(email)
                                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
                return doctorRepository.findByUserId(user.getId())
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                "Doctor profile not found for current user"));
        }

        /**
         * Updates doctor status via DoctorAvailabilityService.
         */
        private void updateDoctorStatus(Long doctorId, DoctorStatus status) {
                DoctorStatusUpdateRequest statusRequest = new DoctorStatusUpdateRequest();
                statusRequest.setStatus(status);
                doctorAvailabilityService.updateStatus(doctorId, statusRequest);
        }

        /**
         * Returns the hospital/tenant name. Uses a simple fallback since tenant name
         * is not directly accessible from TenantContext.
         */
        private String getTenantHospitalName() {
                Long tenantId = TenantContext.getTenantId();
                if (tenantId != null) {
                        java.util.Optional<Tenant> opt = tenantRepository.findById(tenantId);
                        if (opt.isPresent() && opt.get().getHospitalName() != null) {
                                return opt.get().getHospitalName();
                        }
                }
                String tenantKey = TenantContext.getTenantKey();
                return tenantKey != null ? tenantKey : "Hospital";
        }

        private AppointmentResponse mapToAppointmentResponse(Appointment appointment) {
                return AppointmentResponse.builder()
                                .id(appointment.getId())
                                .patientId(appointment.getPatient().getId())
                                .patientName(appointment.getPatient().getFirstName() + " "
                                                + appointment.getPatient().getLastName())
                                .patientCode(appointment.getPatient().getPatientCode())
                                .doctorId(appointment.getDoctor().getId())
                                .doctorName(appointment.getDoctor().getUser().getFullName())
                                .department(appointment.getDoctor().getDepartment() != null
                                                ? appointment.getDoctor().getDepartment().getName()
                                                : null)
                                .appointmentDate(appointment.getAppointmentDate())
                                .appointmentTime(appointment.getAppointmentTime())
                                .type(appointment.getType())
                                .tokenNumber(appointment.getTokenNumber())
                                .status(appointment.getStatus())
                                .notes(appointment.getNotes())
                                .cancellationReason(appointment.getCancellationReason())
                                .checkedInAt(appointment.getCheckedInAt())
                                .consultationStart(appointment.getConsultationStart())
                                .consultationEnd(appointment.getConsultationEnd())
                                .noShowMarkedAt(appointment.getNoShowMarkedAt())
                                .createdAt(appointment.getCreatedAt())
                                .build();
        }

        private DiagnosisResponse mapToDiagnosisResponse(Diagnosis diagnosis) {
                return DiagnosisResponse.builder()
                                .id(diagnosis.getId())
                                .appointmentId(diagnosis.getAppointment().getId())
                                .doctorId(diagnosis.getDoctor().getId())
                                .doctorName(diagnosis.getDoctor().getUser().getFullName())
                                .patientId(diagnosis.getAppointment().getPatient().getId())
                                .patientName(diagnosis.getAppointment().getPatient().getFirstName() + " " +
                                                diagnosis.getAppointment().getPatient().getLastName())
                                .symptoms(diagnosis.getSymptoms())
                                .diagnosis(diagnosis.getDiagnosis())
                                .clinicalNotes(diagnosis.getClinicalNotes())
                                .severity(diagnosis.getSeverity())
                                .followUpDate(diagnosis.getFollowUpDate())
                                .temperature(diagnosis.getTemperature())
                                .bloodPressure(diagnosis.getBloodPressure())
                                .weight(diagnosis.getWeight())
                                .investigations(diagnosis.getInvestigations())
                                .quickPicksJson(diagnosis.getQuickPicksJson())
                                .prescriptions(diagnosis.getPrescriptions().stream()
                                                .map(this::mapToPrescriptionResponse)
                                                .collect(Collectors.toList()))
                                .amended(Boolean.TRUE.equals(diagnosis.getAmended()))
                                .amendedAt(diagnosis.getAmendedAt())
                                .amendedBy(diagnosis.getAmendedBy())
                                .amendmentReason(diagnosis.getAmendmentReason())
                                .createdAt(diagnosis.getCreatedAt())
                                .build();
        }

        private PrescriptionResponse mapToPrescriptionResponse(Prescription prescription) {
                Medicine med = prescription.getMedicine();
                return PrescriptionResponse.builder()
                                .id(prescription.getId())
                                .medicineId(med != null ? med.getId() : null)
                                .medicineName(med != null ? med.getName() : prescription.getCustomMedicineName())
                                .medicineStrength(med != null ? med.getStrength()
                                                : prescription.getCustomMedicineStrength())
                                .medicineForm(med != null ? med.getForm() : prescription.getCustomMedicineForm())
                                .isCustom(med == null)
                                .dictatedMedicineName(prescription.getDictatedMedicineName())
                                .draftConfirmed(prescription.getDraftConfirmed())
                                .dosage(prescription.getDosage())
                                .frequency(prescription.getFrequency())
                                .durationDays(prescription.getDurationDays())
                                .instructions(prescription.getInstructions())
                                .build();
        }

        private QueueEntryResponse mapToQueueEntryResponse(Appointment a) {
                return QueueEntryResponse.builder()
                                .appointmentId(a.getId())
                                .patientId(a.getPatient().getId())
                                .patientName(a.getPatient().getFirstName() + " " + a.getPatient().getLastName())
                                .patientCode(a.getPatient().getPatientCode())
                                .doctorId(a.getDoctor().getId())
                                .doctorName(a.getDoctor().getUser().getFullName())
                                .tokenNumber(a.getTokenNumber())
                                .appointmentTime(a.getAppointmentTime())
                                .status(a.getStatus())
                                .type(a.getType())
                                .checkedInAt(a.getCheckedInAt())
                                .build();
        }

        private PatientResponse mapToPatientResponse(Patient p, List<Appointment> todayAppts, Long preferredDoctorId) {
                PatientResponse resp = PatientResponse.builder()
                                .id(p.getId())
                                .patientCode(p.getPatientCode())
                                .firstName(p.getFirstName())
                                .lastName(p.getLastName())
                                .dateOfBirth(p.getDateOfBirth())
                                .gender(p.getGender())
                                .phone(p.getPhone())
                                .email(p.getEmail())
                                .address(p.getAddress())
                                .bloodGroup(p.getBloodGroup())
                                .allergies(p.getAllergies())
                                .medicalHistory(p.getMedicalHistory())
                                .registeredAt(p.getRegisteredAt())
                                .checkedIn(p.getCheckedIn())
                                .checkedOut(p.getCheckedOut())
                                .build();

                if (todayAppts != null && !todayAppts.isEmpty()) {
                        java.util.Optional<Appointment> activeOpt = todayAppts.stream()
                                        .filter(a -> a.getStatus() == AppointmentStatus.IN_PROGRESS ||
                                                        a.getStatus() == AppointmentStatus.RECALLED ||
                                                        a.getStatus() == AppointmentStatus.CHECKED_IN ||
                                                        a.getStatus() == AppointmentStatus.ON_HOLD ||
                                                        a.getStatus() == AppointmentStatus.BOOKED)
                                        .sorted((a1, a2) -> {
                                                // Prefer logged-in doctor first, then highest active status priority,
                                                // then newest date
                                                boolean own1 = preferredDoctorId != null && a1.getDoctor() != null
                                                                && preferredDoctorId.equals(a1.getDoctor().getId());
                                                boolean own2 = preferredDoctorId != null && a2.getDoctor() != null
                                                                && preferredDoctorId.equals(a2.getDoctor().getId());
                                                if (own1 != own2) {
                                                        return own1 ? -1 : 1;
                                                }
                                                int p1 = a1.getStatus() == AppointmentStatus.IN_PROGRESS ? 0
                                                                : a1.getStatus() == AppointmentStatus.RECALLED ? 1
                                                                                : a1.getStatus() == AppointmentStatus.CHECKED_IN
                                                                                                ? 2
                                                                                                : a1.getStatus() == AppointmentStatus.ON_HOLD
                                                                                                                ? 3
                                                                                                                : 4;
                                                int p2 = a2.getStatus() == AppointmentStatus.IN_PROGRESS ? 0
                                                                : a2.getStatus() == AppointmentStatus.RECALLED ? 1
                                                                                : a2.getStatus() == AppointmentStatus.CHECKED_IN
                                                                                                ? 2
                                                                                                : a2.getStatus() == AppointmentStatus.ON_HOLD
                                                                                                                ? 3
                                                                                                                : 4;
                                                if (p1 != p2) {
                                                        return Integer.compare(p1, p2);
                                                }
                                                LocalDate d1 = a1.getAppointmentDate();
                                                LocalDate d2 = a2.getAppointmentDate();
                                                if (d1 != null && d2 != null && !d1.equals(d2)) {
                                                        return d2.compareTo(d1);
                                                }
                                                return Long.compare(a2.getId() != null ? a2.getId() : 0L,
                                                                a1.getId() != null ? a1.getId() : 0L);
                                        })
                                        .findFirst();

                        if (activeOpt.isPresent()) {
                                Appointment appt = activeOpt.get();
                                resp.setActiveAppointmentId(appt.getId());
                                resp.setActiveAppointmentStatus(appt.getStatus().name());
                                resp.setActiveAppointmentDate(appt.getAppointmentDate());
                                resp.setActiveTokenNumber(appt.getTokenNumber());
                                if (appt.getDoctor() != null && appt.getDoctor().getUser() != null) {
                                        resp.setActiveAppointmentDoctorId(appt.getDoctor().getId());
                                        resp.setActiveAppointmentDoctorName(appt.getDoctor().getUser().getFullName());
                                }
                                if (appt.getStatus() == AppointmentStatus.IN_PROGRESS
                                                || appt.getStatus() == AppointmentStatus.RECALLED
                                                || appt.getStatus() == AppointmentStatus.CHECKED_IN
                                                || appt.getStatus() == AppointmentStatus.ON_HOLD) {
                                        resp.setCheckedIn(true);
                                        resp.setCheckedOut(false);
                                } else if (appt.getStatus() == AppointmentStatus.BOOKED) {
                                        resp.setCheckedOut(false);
                                }
                        } else {
                                // No active appointment — expose today's latest terminal status (COMPLETED /
                                // NO_SHOW / CANCELLED)
                                // so the UI renders the real status instead of stale patient-level flags.
                                todayAppts.stream()
                                                .sorted((a1, a2) -> {
                                                        boolean own1 = preferredDoctorId != null
                                                                        && a1.getDoctor() != null
                                                                        && preferredDoctorId
                                                                                        .equals(a1.getDoctor().getId());
                                                        boolean own2 = preferredDoctorId != null
                                                                        && a2.getDoctor() != null
                                                                        && preferredDoctorId
                                                                                        .equals(a2.getDoctor().getId());
                                                        if (own1 != own2) {
                                                                return own1 ? -1 : 1;
                                                        }
                                                        return Long.compare(a2.getId() != null ? a2.getId() : 0L,
                                                                        a1.getId() != null ? a1.getId() : 0L);
                                                })
                                                .findFirst()
                                                .ifPresent(appt -> {
                                                        resp.setActiveAppointmentId(appt.getId());
                                                        resp.setActiveAppointmentStatus(appt.getStatus() != null
                                                                        ? appt.getStatus().name()
                                                                        : null);
                                                        resp.setActiveAppointmentDate(appt.getAppointmentDate());
                                                        resp.setActiveTokenNumber(appt.getTokenNumber());
                                                        if (appt.getDoctor() != null
                                                                        && appt.getDoctor().getUser() != null) {
                                                                resp.setActiveAppointmentDoctorId(
                                                                                appt.getDoctor().getId());
                                                                resp.setActiveAppointmentDoctorName(appt.getDoctor()
                                                                                .getUser().getFullName());
                                                        }
                                                });
                        }
                }

                return resp;
        }
}
