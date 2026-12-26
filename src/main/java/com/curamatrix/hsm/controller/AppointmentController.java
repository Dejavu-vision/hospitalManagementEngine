package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.request.AppointmentRequest;
import com.curamatrix.hsm.dto.request.WalkInRequest;
import com.curamatrix.hsm.dto.response.AppointmentResponse;
import com.curamatrix.hsm.dto.response.SlotResponse;
import com.curamatrix.hsm.dto.response.StatusLogResponse;
import com.curamatrix.hsm.enums.AppointmentStatus;
import com.curamatrix.hsm.enums.AppointmentType;
import com.curamatrix.hsm.service.AppointmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/appointments")
@RequiredArgsConstructor
@io.swagger.v3.oas.annotations.tags.Tag(name = "4. Appointments", description = "Appointment booking and queue management")
public class AppointmentController {

    private final AppointmentService appointmentService;

    @PostMapping
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> bookAppointment(@Valid @RequestBody AppointmentRequest request) {
        log.info("Booking appointment for patient: {}", request.getPatientId());
        AppointmentResponse response = appointmentService.bookAppointment(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/walk-in")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> createWalkIn(@Valid @RequestBody WalkInRequest request) {
        log.info("Creating walk-in appointment for patient: {}", request.getPatientId());
        AppointmentResponse response = appointmentService.createWalkIn(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> getAppointmentById(@PathVariable Long id) {
        AppointmentResponse response = appointmentService.getAppointmentById(id);
        return ResponseEntity.ok(response);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<Page<AppointmentResponse>> getAppointments(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Long doctorId,
            @RequestParam(required = false) Long patientId,
            @RequestParam(required = false) AppointmentStatus status,
            @RequestParam(required = false) AppointmentType type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        
        Pageable pageable = PageRequest.of(page, size);
        Page<AppointmentResponse> appointments = appointmentService.getAppointments(
                date, doctorId, patientId, status, type, pageable);
        return ResponseEntity.ok(appointments);
    }

    @GetMapping("/doctor/{doctorId}/slots")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<SlotResponse> getAvailableSlots(
            @PathVariable Long doctorId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        SlotResponse response = appointmentService.getAvailableSlots(doctorId, date);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/doctor/{doctorId}/today")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN')")
    public ResponseEntity<List<AppointmentResponse>> getTodayQueue(@PathVariable Long doctorId) {
        List<AppointmentResponse> queue = appointmentService.getTodayQueue(doctorId);
        return ResponseEntity.ok(queue);
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> updateStatus(
            @PathVariable Long id,
            @RequestParam AppointmentStatus status,
            @RequestParam(required = false) String cancellationReason) {
        log.info("Updating appointment {} status to {}", id, status);
        AppointmentResponse response = appointmentService.updateStatus(id, status, cancellationReason);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/recall")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> recallToken(@PathVariable Long id) {
        log.info("Recalling token for appointment: {}", id);
        AppointmentResponse response = appointmentService.recallToken(id);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/hold")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> holdAppointment(@PathVariable Long id) {
        log.info("Holding appointment: {}", id);
        AppointmentResponse response = appointmentService.holdAppointment(id);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/resume")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> resumeAppointment(@PathVariable Long id) {
        log.info("Resuming appointment: {}", id);
        AppointmentResponse response = appointmentService.resumeAppointment(id);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{id}/reassign")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<AppointmentResponse> reassignDoctor(
            @PathVariable Long id,
            @RequestParam Long newDoctorId,
            @RequestParam(value = "position", defaultValue = "BOTTOM") String position) {
        return ResponseEntity.ok(appointmentService.reassignDoctor(id, newDoctorId, position));
    }

    @GetMapping("/{id}/status-log")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'DOCTOR', 'ADMIN')")
    public ResponseEntity<List<StatusLogResponse>> getStatusLog(@PathVariable Long id) {
        return ResponseEntity.ok(appointmentService.getStatusLog(id));
    }
}
