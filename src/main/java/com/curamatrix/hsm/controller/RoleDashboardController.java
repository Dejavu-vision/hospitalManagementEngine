package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.service.RoleDashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;

/**
 * Dedicated role-based dashboard aggregation endpoints.
 * All queries are strictly scoped to TenantContext.getTenantId() (never trusted from client params).
 */
@Slf4j
@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
@Tag(name = "Role Dashboards", description = "Role-specific real-time hospital dashboard aggregations")
public class RoleDashboardController {

    private final RoleDashboardService roleDashboardService;

    @GetMapping("/admin")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Hospital Admin Dashboard")
    public ResponseEntity<Map<String, Object>> adminDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getAdminDashboard(startDate, endDate));
    }

    @GetMapping("/receptionist")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Receptionist Dashboard")
    public ResponseEntity<Map<String, Object>> receptionistDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getReceptionistDashboard(startDate, endDate));
    }

    @GetMapping("/doctor")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Doctor Dashboard")
    public ResponseEntity<Map<String, Object>> doctorDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getDoctorDashboard(startDate, endDate));
    }

    @GetMapping("/nurse")
    @PreAuthorize("hasAnyRole('NURSE', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Nurse Dashboard")
    public ResponseEntity<Map<String, Object>> nurseDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getNurseDashboard(startDate, endDate));
    }

    @GetMapping("/accountant")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'SUPER_ADMIN')")
    @Operation(summary = "Accountant / Finance Dashboard")
    public ResponseEntity<Map<String, Object>> accountantDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getAccountantDashboard(startDate, endDate));
    }

    @GetMapping("/pharmacist")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Pharmacist Dashboard")
    public ResponseEntity<Map<String, Object>> pharmacistDashboard(
            @RequestParam(defaultValue = "60") int expiryDays) {
        return ResponseEntity.ok(roleDashboardService.getPharmacistDashboard(expiryDays));
    }

    @GetMapping("/lab")
    @PreAuthorize("hasAnyRole('LAB_STAFF', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Lab Technician Dashboard")
    public ResponseEntity<Map<String, Object>> labDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getLabDashboard(startDate, endDate));
    }

    @GetMapping("/hr")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "HR Admin Dashboard")
    public ResponseEntity<Map<String, Object>> hrDashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ResponseEntity.ok(roleDashboardService.getHrDashboard(startDate, endDate));
    }
}
