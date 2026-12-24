package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.request.DiagnosisRequest;
import com.curamatrix.hsm.dto.response.DiagnosisResponse;
import com.curamatrix.hsm.service.DiagnosisService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/diagnoses")
@RequiredArgsConstructor
@io.swagger.v3.oas.annotations.tags.Tag(name = "5. Diagnosis", description = "Patient diagnosis management")
public class DiagnosisController {

    private final DiagnosisService diagnosisService;

    @PostMapping
    @PreAuthorize("hasRole('DOCTOR')")
    public ResponseEntity<DiagnosisResponse> createDiagnosis(@Valid @RequestBody DiagnosisRequest request) {
        log.info("Creating diagnosis for appointment: {}", request.getAppointmentId());
        DiagnosisResponse response = diagnosisService.createDiagnosis(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<DiagnosisResponse> getDiagnosis(@PathVariable Long id) {
        DiagnosisResponse response = diagnosisService.getDiagnosisById(id);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/appointment/{appointmentId}")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<DiagnosisResponse> getDiagnosisByAppointment(@PathVariable Long appointmentId) {
        DiagnosisResponse response = diagnosisService.getDiagnosisByAppointmentId(appointmentId);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('DOCTOR')")
    public ResponseEntity<DiagnosisResponse> updateDiagnosis(
            @PathVariable Long id,
            @Valid @RequestBody DiagnosisRequest request) {
        log.info("Updating diagnosis: {}", id);
        DiagnosisResponse response = diagnosisService.updateDiagnosis(id, request);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/patient/{patientId}")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN', 'RECEPTIONIST')")
    public ResponseEntity<List<DiagnosisResponse>> getPatientDiagnosisHistory(@PathVariable Long patientId) {
        List<DiagnosisResponse> responses = diagnosisService.getDiagnosesByPatientId(patientId);
        return ResponseEntity.ok(responses);
    }

    /**
     * Doctor-scoped patient history — only visits handled by the authenticated doctor,
     * including today's appointments even without a submitted diagnosis.
     * Used by the "History" drawer on the My Patients page.
     */
    @GetMapping("/patient/{patientId}/my-history")
    @PreAuthorize("hasRole('DOCTOR')")
    public ResponseEntity<List<DiagnosisResponse>> getMyPatientHistory(@PathVariable Long patientId) {
        log.info("Fetching doctor-scoped history for patient: {}", patientId);
        List<DiagnosisResponse> responses = diagnosisService.getDoctorScopedPatientHistory(patientId);
        return ResponseEntity.ok(responses);
    }
}
