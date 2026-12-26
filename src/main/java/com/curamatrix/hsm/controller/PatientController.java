package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.PatientRequest;
import com.curamatrix.hsm.dto.response.PatientResponse;
import com.curamatrix.hsm.dto.response.PatientSummaryResponse;
import com.curamatrix.hsm.dto.response.PatientVisitHistoryResponse;
import com.curamatrix.hsm.service.PatientService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/patients")
@RequiredArgsConstructor
@io.swagger.v3.oas.annotations.tags.Tag(name = "3. Patients", description = "Patient registration and management (Receptionist/Doctor)")
public class PatientController {

    private final PatientService patientService;

    @PostMapping
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<PatientResponse> registerPatient(@Valid @RequestBody PatientRequest request) {
        log.info("Registering new patient: {} {}", request.getFirstName(), request.getLastName());
        PatientResponse response = patientService.registerPatient(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/check-duplicate")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<com.curamatrix.hsm.dto.response.DuplicateCheckResponse> checkDuplicate(@RequestBody PatientRequest request) {
        return ResponseEntity.ok(patientService.checkDuplicate(request));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<Page<PatientResponse>> searchPatients(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String gender,
            @RequestParam(required = false) String bloodGroup,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "registeredAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir) {

        Sort sort = sortDir.equalsIgnoreCase("asc") ? Sort.by(sortBy).ascending() : Sort.by(sortBy).descending();
        Pageable pageable = PageRequest.of(page, size, sort);
        Page<PatientResponse> patients = patientService.searchPatients(search, gender, bloodGroup, fromDate, toDate, pageable);
        return ResponseEntity.ok(patients);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<PatientResponse> getPatientById(@PathVariable Long id) {
        PatientResponse response = patientService.getPatientById(id);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<PatientResponse> updatePatient(
            @PathVariable Long id,
            @Valid @RequestBody PatientRequest request) {
        log.info("Updating patient: {}", id);
        PatientResponse response = patientService.updatePatient(id, request);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{id}/checkin")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<PatientResponse> checkInPatient(@PathVariable Long id) {
        log.info("Checking in patient: {}", id);
        return ResponseEntity.ok(patientService.checkInPatient(id));
    }

    @PutMapping("/{id}/checkout")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<PatientResponse> checkOutPatient(@PathVariable Long id) {
        log.info("Checking out patient: {}", id);
        return ResponseEntity.ok(patientService.checkOutPatient(id));
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<PatientVisitHistoryResponse> getVisitHistory(@PathVariable Long id) {
        return ResponseEntity.ok(patientService.getVisitHistory(id));
    }

    /**
     * Reception desk search — returns patient list with inline case paper status.
     * Used by the search bar (debounced 300ms) on ReceptionDesk.jsx.
     * GET /api/patients/search?q={term}
     */
    @GetMapping("/search")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<List<PatientSummaryResponse>> searchPatientsWithStatus(
            @RequestParam(required = false, defaultValue = "") String q) {
        List<PatientSummaryResponse> results =
                patientService.searchPatientsWithCasePaper(q, TenantContext.getTenantId());
        return ResponseEntity.ok(results);
    }
}
