package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.response.*;
import com.curamatrix.hsm.entity.Appointment;
import com.curamatrix.hsm.entity.Doctor;
import com.curamatrix.hsm.entity.Patient;
import com.curamatrix.hsm.enums.AppointmentStatus;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Reporting and analytics service.
 * Provides aggregated data for both Super Admin (platform-wide) and Hospital Admin (tenant-scoped).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportService {

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final PatientRepository patientRepository;
    private final AppointmentRepository appointmentRepository;
    private final DoctorRepository doctorRepository;

    // ─── Super Admin Reports ─────────────────────────────────────

    /**
     * Platform-wide summary: total tenants, active/suspended, total users, total patients.
     */
    @Transactional(readOnly = true)
    public PlatformSummaryResponse getPlatformSummary() {
        long totalTenants = tenantRepository.count();
        long activeHospitals = tenantRepository.countByIsActive(true);
        long suspendedHospitals = tenantRepository.countByIsActive(false);
        long totalUsers = userRepository.count();
        long totalPatients = patientRepository.count();
        long totalAppointments = appointmentRepository.count();

        return PlatformSummaryResponse.builder()
                .totalTenants(totalTenants)
                .activeHospitals(activeHospitals)
                .suspendedHospitals(suspendedHospitals)
                .totalUsers(totalUsers)
                .totalPatients(totalPatients)
                .totalAppointments(totalAppointments)
                .build();
    }

    // ─── Hospital Admin Reports ──────────────────────────────────

    /**
     * Appointment statistics filtered by date range, strictly scoped to the current tenant
     * and computed via SQL GROUP BY aggregation instead of day-by-day entity loops.
     */
    @Transactional(readOnly = true)
    public AppointmentStatsResponse getAppointmentStats(LocalDate startDate, LocalDate endDate) {
        Long tenantId = TenantContext.getTenantId();
        if (startDate == null) startDate = LocalDate.now().minusDays(30);
        if (endDate == null) endDate = LocalDate.now();

        List<Object[]> rows = appointmentRepository.countDoctorStatusByDateRangeAndTenant(startDate, endDate, tenantId);

        long total = 0;
        long completed = 0;
        long cancelled = 0;
        long booked = 0;
        long inProgress = 0;

        Map<Long, Map<String, Object>> doctorMap = new LinkedHashMap<>();
        for (Object[] row : rows) {
            Long docId = (Long) row[0];
            String docName = (String) row[1];
            AppointmentStatus status = (AppointmentStatus) row[2];
            long count = ((Number) row[3]).longValue();

            total += count;
            if (status == AppointmentStatus.COMPLETED) completed += count;
            else if (status == AppointmentStatus.CANCELLED) cancelled += count;
            else if (status == AppointmentStatus.BOOKED) booked += count;
            else if (status == AppointmentStatus.IN_PROGRESS) inProgress += count;

            Map<String, Object> docStat = doctorMap.computeIfAbsent(docId, id -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("doctorId", id);
                m.put("doctorName", docName);
                m.put("totalAppointments", 0L);
                m.put("completed", 0L);
                m.put("cancelled", 0L);
                return m;
            });
            docStat.put("totalAppointments", (Long) docStat.get("totalAppointments") + count);
            if (status == AppointmentStatus.COMPLETED) {
                docStat.put("completed", (Long) docStat.get("completed") + count);
            } else if (status == AppointmentStatus.CANCELLED) {
                docStat.put("cancelled", (Long) docStat.get("cancelled") + count);
            }
        }

        double completionRate = total > 0 ? (double) completed / total * 100 : 0;
        double cancellationRate = total > 0 ? (double) cancelled / total * 100 : 0;

        return AppointmentStatsResponse.builder()
                .totalAppointments(total)
                .completed(completed)
                .cancelled(cancelled)
                .booked(booked)
                .inProgress(inProgress)
                .completionRate(Math.round(completionRate * 10.0) / 10.0)
                .cancellationRate(Math.round(cancellationRate * 10.0) / 10.0)
                .byDoctor(new ArrayList<>(doctorMap.values()))
                .build();
    }

    /**
     * Doctor workload report for the current tenant: 2 queries total (doctors + grouped today counts).
     */
    @Transactional(readOnly = true)
    public DoctorWorkloadResponse getDoctorWorkload() {
        Long tenantId = TenantContext.getTenantId();
        LocalDate today = LocalDate.now();
        List<Doctor> doctors = doctorRepository.findWithUserAndDepartmentByTenantId(tenantId);
        List<Object[]> todayRows = appointmentRepository.countDoctorStatusByDateRangeAndTenant(today, today, tenantId);

        Map<Long, long[]> countsByDoctor = new HashMap<>(); // [total, completed, pending]
        for (Object[] row : todayRows) {
            Long docId = (Long) row[0];
            AppointmentStatus status = (AppointmentStatus) row[2];
            long count = ((Number) row[3]).longValue();
            long[] bucket = countsByDoctor.computeIfAbsent(docId, k -> new long[3]);
            bucket[0] += count;
            if (status == AppointmentStatus.COMPLETED) {
                bucket[1] += count;
            } else if (status != AppointmentStatus.CANCELLED) {
                bucket[2] += count;
            }
        }

        List<Map<String, Object>> doctorStats = doctors.stream()
                .map(doctor -> {
                    long[] counts = countsByDoctor.getOrDefault(doctor.getId(), new long[3]);
                    Map<String, Object> stats = new LinkedHashMap<>();
                    stats.put("doctorId", doctor.getId());
                    stats.put("doctorName", doctor.getUser().getFullName());
                    stats.put("department", doctor.getDepartment() != null ? doctor.getDepartment().getName() : "N/A");
                    stats.put("todayAppointments", counts[0]);
                    stats.put("todayCompleted", counts[1]);
                    stats.put("todayPending", counts[2]);
                    return stats;
                })
                .toList();

        return DoctorWorkloadResponse.builder()
                .totalDoctors(doctors.size())
                .doctorStats(doctorStats)
                .build();
    }

    /**
     * Patient registration trends strictly scoped to the current tenant.
     */
    @Transactional(readOnly = true)
    public PatientTrendResponse getPatientTrends() {
        Long tenantId = TenantContext.getTenantId();
        long totalPatients = patientRepository.countByTenantId(tenantId);

        LocalDate today = LocalDate.now();
        LocalDateTime monthStart = today.withDayOfMonth(1).atStartOfDay();
        LocalDateTime weekStart = today.minusDays(today.getDayOfWeek().getValue() - 1L).atStartOfDay();
        LocalDateTime sixMonthsStart = today.minusMonths(5).withDayOfMonth(1).atStartOfDay();

        long patientsThisMonth = patientRepository.countByTenantIdAndRegisteredAtGreaterThanEqual(tenantId, monthStart);
        long patientsThisWeek = patientRepository.countByTenantIdAndRegisteredAtGreaterThanEqual(tenantId, weekStart);

        Map<String, Long> monthCounts = new HashMap<>();
        for (Object[] row : patientRepository.countMonthlyRegistrationsByTenant(tenantId, sixMonthsStart)) {
            int y = ((Number) row[0]).intValue();
            int m = ((Number) row[1]).intValue();
            long cnt = ((Number) row[2]).longValue();
            monthCounts.put(y + "-" + m, cnt);
        }

        List<Map<String, Object>> monthlyTrend = new ArrayList<>();
        for (int i = 5; i >= 0; i--) {
            LocalDate monthDate = today.minusMonths(i);
            Map<String, Object> monthData = new LinkedHashMap<>();
            monthData.put("month", monthDate.getMonth().name());
            monthData.put("year", monthDate.getYear());
            monthData.put("registrations", monthCounts.getOrDefault(monthDate.getYear() + "-" + monthDate.getMonthValue(), 0L));
            monthlyTrend.add(monthData);
        }

        return PatientTrendResponse.builder()
                .totalPatients(totalPatients)
                .patientsThisMonth(patientsThisMonth)
                .patientsThisWeek(patientsThisWeek)
                .monthlyTrend(monthlyTrend)
                .build();
    }
}
