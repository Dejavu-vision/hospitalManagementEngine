package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.entity.Doctor;
import com.curamatrix.hsm.entity.MedicineInventory;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.enums.AdmissionStatus;
import com.curamatrix.hsm.enums.AppointmentStatus;
import com.curamatrix.hsm.enums.BedStatus;
import com.curamatrix.hsm.enums.PaymentMethod;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.enums.PreAuthStatus;
import com.curamatrix.hsm.enums.Shift;
import com.curamatrix.hsm.enums.TestStatus;
import com.curamatrix.hsm.repository.DoctorRepository;
import com.curamatrix.hsm.repository.TenantRepository;
import com.curamatrix.hsm.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Role-based dashboard aggregation service.
 * Strictly enforces tenantId isolation from TenantContext and executes
 * database-level COUNT / SUM / GROUP BY and bounded LIMIT queries.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RoleDashboardService {

    @PersistenceContext
    private EntityManager em;

    private final UserRepository userRepository;
    private final DoctorRepository doctorRepository;
    private final TenantRepository tenantRepository;

    private Long requireTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required.");
        }
        return tenantId;
    }

    private LocalDate[] resolveDateRange(LocalDate startDate, LocalDate endDate, int defaultDays) {
        LocalDate end = endDate != null ? endDate : LocalDate.now();
        LocalDate start = startDate != null ? startDate : end.minusDays(defaultDays - 1L);
        if (start.isAfter(end)) {
            LocalDate tmp = start;
            start = end;
            end = tmp;
        }
        // Cap excessively wide ranges to keep trend charts responsive
        if (ChronoUnit.DAYS.between(start, end) > 365) {
            start = end.minusDays(365);
        }
        return new LocalDate[]{start, end};
    }

    private Map<String, Object> baseMeta(Long tenantId, String roleView, LocalDate start, LocalDate end) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("roleView", roleView);
        meta.put("tenantId", tenantId);
        meta.put("hospitalName", tenantRepository.findById(tenantId)
                .map(t -> t.getHospitalName()).orElse("CuraMatrix Hospital"));
        meta.put("startDate", start.toString());
        meta.put("endDate", end.toString());
        meta.put("generatedAt", LocalDateTime.now().toString());
        return meta;
    }

    private BigDecimal bd(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b.setScale(2, RoundingMode.HALF_UP);
        return BigDecimal.valueOf(((Number) v).doubleValue()).setScale(2, RoundingMode.HALF_UP);
    }

    private long lng(Object v) {
        return v == null ? 0L : ((Number) v).longValue();
    }

    private double pct(long part, long total) {
        if (total <= 0) return 0.0;
        return Math.round((part * 1000.0) / total) / 10.0;
    }

    private List<Map<String, Object>> buildDailySeries(LocalDate start, LocalDate end,
                                                       Map<LocalDate, BigDecimal> values, String valueKey) {
        List<Map<String, Object>> series = new ArrayList<>();
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        // For ranges > 45 days, bucket visually? Return up to 90 daily points cleanly; if >90, sample by week
        if (days <= 90) {
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                Map<String, Object> point = new LinkedHashMap<>();
                point.put("date", d.toString());
                point.put("label", d.getMonthValue() + "/" + d.getDayOfMonth());
                point.put(valueKey, values.getOrDefault(d, BigDecimal.ZERO));
                series.add(point);
            }
        } else {
            LocalDate cursor = start;
            while (!cursor.isAfter(end)) {
                LocalDate bucketEnd = cursor.plusDays(6);
                if (bucketEnd.isAfter(end)) bucketEnd = end;
                BigDecimal sum = BigDecimal.ZERO;
                for (LocalDate d = cursor; !d.isAfter(bucketEnd); d = d.plusDays(1)) {
                    sum = sum.add(values.getOrDefault(d, BigDecimal.ZERO));
                }
                Map<String, Object> point = new LinkedHashMap<>();
                point.put("date", cursor.toString());
                point.put("label", cursor.getMonthValue() + "/" + cursor.getDayOfMonth());
                point.put(valueKey, sum);
                series.add(point);
                cursor = bucketEnd.plusDays(1);
            }
        }
        return series;
    }

    private Map<String, Long> countBedsByStatus(Long tenantId) {
        Map<String, Long> map = new LinkedHashMap<>();
        for (BedStatus s : BedStatus.values()) {
            map.put(s.name(), 0L);
        }
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createQuery(
                "SELECT b.status, COUNT(b) FROM Bed b WHERE b.tenantId = :t GROUP BY b.status")
                .setParameter("t", tenantId)
                .getResultList();
        for (Object[] r : rows) {
            if (r[0] != null) map.put(((BedStatus) r[0]).name(), lng(r[1]));
        }
        return map;
    }

    private List<Map<String, Object>> wardOccupancy(Long tenantId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createQuery(
                "SELECT w.id, w.name, w.floor, b.status, COUNT(b) " +
                "FROM Bed b JOIN b.room r JOIN r.ward w " +
                "WHERE b.tenantId = :t GROUP BY w.id, w.name, w.floor, b.status ORDER BY w.name ASC")
                .setParameter("t", tenantId)
                .getResultList();
        Map<Long, Map<String, Object>> wards = new LinkedHashMap<>();
        for (Object[] r : rows) {
            Long id = (Long) r[0];
            BedStatus status = (BedStatus) r[3];
            long count = lng(r[4]);
            Map<String, Object> w = wards.computeIfAbsent(id, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("wardId", id);
                m.put("wardName", r[1]);
                m.put("floor", r[2] != null ? r[2] : "");
                m.put("total", 0L);
                m.put("occupied", 0L);
                m.put("available", 0L);
                m.put("cleaning", 0L);
                m.put("maintenance", 0L);
                return m;
            });
            w.put("total", lng(w.get("total")) + count);
            if (status == BedStatus.OCCUPIED) w.put("occupied", lng(w.get("occupied")) + count);
            else if (status == BedStatus.AVAILABLE) w.put("available", lng(w.get("available")) + count);
            else if (status == BedStatus.CLEANING) w.put("cleaning", lng(w.get("cleaning")) + count);
            else if (status == BedStatus.MAINTENANCE) w.put("maintenance", lng(w.get("maintenance")) + count);
        }
        for (Map<String, Object> w : wards.values()) {
            w.put("occupancyRate", pct(lng(w.get("occupied")), lng(w.get("total"))));
        }
        return new ArrayList<>(wards.values());
    }

    // ─── 1. HOSPITAL ADMIN DASHBOARD ─────────────────────────────────────────

    public Map<String, Object> getAdminDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 30);
        LocalDate start = range[0], end = range[1];
        LocalDate today = LocalDate.now();
        LocalDateTime startDt = start.atStartOfDay();
        LocalDateTime endDt = end.plusDays(1).atStartOfDay();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();

        long totalPatients = lng(em.createQuery(
                "SELECT COUNT(p) FROM Patient p WHERE p.tenantId = :t")
                .setParameter("t", tenantId).getSingleResult());
        long newPatientsInRange = lng(em.createQuery(
                "SELECT COUNT(p) FROM Patient p WHERE p.tenantId = :t AND p.registeredAt >= :s AND p.registeredAt < :e")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        long newPatientsToday = lng(em.createQuery(
                "SELECT COUNT(p) FROM Patient p WHERE p.tenantId = :t AND p.registeredAt >= :s AND p.registeredAt < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());

        long activeStaff = lng(em.createQuery(
                "SELECT COUNT(u) FROM User u WHERE u.tenantId = :t AND u.isActive = true")
                .setParameter("t", tenantId).getSingleResult());
        long activeDoctors = lng(em.createQuery(
                "SELECT COUNT(d) FROM Doctor d JOIN d.user u WHERE u.tenantId = :t AND u.isActive = true")
                .setParameter("t", tenantId).getSingleResult());

        // Revenue & Outstanding
        BigDecimal revenueInRange = bd(em.createQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        BigDecimal revenueToday = bd(em.createQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());
        BigDecimal outstandingBalance = bd(em.createQuery(
                "SELECT COALESCE(SUM(b.netAmount - b.paidAmount), 0) FROM Billing b " +
                "WHERE b.tenantId = :t AND b.paymentStatus IN (:st)")
                .setParameter("t", tenantId)
                .setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL))
                .getSingleResult());
        long pendingDiscounts = lng(em.createQuery(
                "SELECT COUNT(b) FROM Billing b WHERE b.tenantId = :t AND b.discountApproved = false AND b.paymentStatus <> :c")
                .setParameter("t", tenantId).setParameter("c", PaymentStatus.CANCELLED).getSingleResult());

        // Appointments in range & today
        @SuppressWarnings("unchecked")
        List<Object[]> apptStatusRows = em.createQuery(
                "SELECT a.status, COUNT(a) FROM Appointment a WHERE a.tenantId = :t AND a.appointmentDate BETWEEN :s AND :e GROUP BY a.status")
                .setParameter("t", tenantId).setParameter("s", start).setParameter("e", end).getResultList();
        long totalAppts = 0, completedAppts = 0, cancelledAppts = 0;
        Map<String, Long> apptStatusBreakdown = new LinkedHashMap<>();
        for (Object[] r : apptStatusRows) {
            String st = ((AppointmentStatus) r[0]).name();
            long c = lng(r[1]);
            apptStatusBreakdown.put(st, c);
            totalAppts += c;
            if (r[0] == AppointmentStatus.COMPLETED) completedAppts += c;
            if (r[0] == AppointmentStatus.CANCELLED) cancelledAppts += c;
        }
        long todayAppts = lng(em.createQuery(
                "SELECT COUNT(a) FROM Appointment a WHERE a.tenantId = :t AND a.appointmentDate = :d")
                .setParameter("t", tenantId).setParameter("d", today).getSingleResult());

        // IPD Admissions & Beds
        long activeAdmissions = lng(em.createQuery(
                "SELECT COUNT(a) FROM IpdAdmission a WHERE a.tenantId = :t AND a.status = :st")
                .setParameter("t", tenantId).setParameter("st", AdmissionStatus.ADMITTED).getSingleResult());
        long admissionsInRange = lng(em.createQuery(
                "SELECT COUNT(a) FROM IpdAdmission a WHERE a.tenantId = :t AND a.admissionTime >= :s AND a.admissionTime < :e")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        long dischargesInRange = lng(em.createQuery(
                "SELECT COUNT(a) FROM IpdAdmission a WHERE a.tenantId = :t AND a.status = :st AND a.actualDischargeTime >= :s AND a.actualDischargeTime < :e")
                .setParameter("t", tenantId).setParameter("st", AdmissionStatus.DISCHARGED)
                .setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        Map<String, Long> bedBreakdown = countBedsByStatus(tenantId);
        long totalBeds = bedBreakdown.values().stream().mapToLong(Long::longValue).sum();
        long occupiedBeds = bedBreakdown.getOrDefault(BedStatus.OCCUPIED.name(), 0L);

        // Daily Appointments trend
        @SuppressWarnings("unchecked")
        List<Object[]> apptDailyRows = em.createQuery(
                "SELECT a.appointmentDate, COUNT(a) FROM Appointment a WHERE a.tenantId = :t AND a.appointmentDate BETWEEN :s AND :e GROUP BY a.appointmentDate ORDER BY a.appointmentDate")
                .setParameter("t", tenantId).setParameter("s", start).setParameter("e", end).getResultList();
        Map<LocalDate, BigDecimal> apptDailyMap = new HashMap<>();
        for (Object[] r : apptDailyRows) {
            apptDailyMap.put((LocalDate) r[0], BigDecimal.valueOf(lng(r[1])));
        }

        // Daily Revenue trend
        @SuppressWarnings("unchecked")
        List<Object[]> revDailyRows = em.createQuery(
                "SELECT FUNCTION('DATE', p.timestamp), COALESCE(SUM(p.amount), 0) FROM Payment p " +
                "WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e GROUP BY FUNCTION('DATE', p.timestamp)")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getResultList();
        Map<LocalDate, BigDecimal> revDailyMap = new HashMap<>();
        for (Object[] r : revDailyRows) {
            LocalDate d = toLocalDate(r[0]);
            if (d != null) revDailyMap.put(d, bd(r[1]));
        }

        // Department performance
        @SuppressWarnings("unchecked")
        List<Object[]> deptRows = em.createQuery(
                "SELECT COALESCE(dep.name, 'Unassigned'), COUNT(a), " +
                "SUM(CASE WHEN a.status = :comp THEN 1 ELSE 0 END) " +
                "FROM Appointment a JOIN a.doctor d LEFT JOIN d.department dep " +
                "WHERE a.tenantId = :t AND a.appointmentDate BETWEEN :s AND :e " +
                "GROUP BY dep.name ORDER BY COUNT(a) DESC")
                .setParameter("t", tenantId).setParameter("s", start).setParameter("e", end)
                .setParameter("comp", AppointmentStatus.COMPLETED).getResultList();
        List<Map<String, Object>> departmentPerformance = new ArrayList<>();
        for (Object[] r : deptRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            long cnt = lng(r[1]);
            long comp = lng(r[2]);
            m.put("department", r[0]);
            m.put("appointments", cnt);
            m.put("completed", comp);
            m.put("completionRate", pct(comp, cnt));
            departmentPerformance.add(m);
        }

        // Alerts
        long unpaidDischarged = lng(em.createQuery(
                "SELECT COUNT(b) FROM Billing b WHERE b.tenantId = :t AND b.ipdAdmission IS NOT NULL " +
                "AND b.ipdAdmission.status = :ds AND b.paymentStatus IN (:ps)")
                .setParameter("t", tenantId).setParameter("ds", AdmissionStatus.DISCHARGED)
                .setParameter("ps", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL)).getSingleResult());
        long pendingLabs = lng(em.createQuery(
                "SELECT COUNT(lt) FROM LabTest lt WHERE lt.tenantId = :t AND lt.status = :st")
                .setParameter("t", tenantId).setParameter("st", TestStatus.PENDING).getSingleResult());
        long lowStockMeds = lng(em.createQuery(
                "SELECT COUNT(mi) FROM MedicineInventory mi WHERE mi.quantity <= 20").getSingleResult());
        long expiringMeds = lng(em.createQuery(
                "SELECT COUNT(mi) FROM MedicineInventory mi WHERE mi.expiryDate <= :d")
                .setParameter("d", today.plusDays(60)).getSingleResult());

        List<Map<String, Object>> alerts = new ArrayList<>();
        if (pendingDiscounts > 0) alerts.add(alert("warning", pendingDiscounts + " discount approval(s) pending review", "/reception/billing"));
        if (unpaidDischarged > 0) alerts.add(alert("danger", unpaidDischarged + " discharged IPD bill(s) remain unpaid", "/reception/billing"));
        if (pendingLabs > 0) alerts.add(alert("info", pendingLabs + " lab test(s) awaiting processing", "/lab/dashboard"));
        if (bedBreakdown.getOrDefault(BedStatus.CLEANING.name(), 0L) > 0) {
            alerts.add(alert("info", bedBreakdown.get(BedStatus.CLEANING.name()) + " bed(s) awaiting cleaning", "/ipd/beds"));
        }
        if (lowStockMeds > 0) alerts.add(alert("warning", lowStockMeds + " medicine batch(es) low in stock (≤ 20 units)", "/pharmacy/overview"));
        if (expiringMeds > 0) alerts.add(alert("danger", expiringMeds + " medicine batch(es) expired or expiring within 60 days", "/pharmacy/overview"));

        // Recent activity (latest 8 patients + admissions)
        List<Map<String, Object>> recentActivities = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Object[]> latestAppts = em.createQuery(
                "SELECT a.id, p.firstName, p.lastName, u.fullName, a.status, a.appointmentDate, a.createdAt " +
                "FROM Appointment a JOIN a.patient p JOIN a.doctor d JOIN d.user u " +
                "WHERE a.tenantId = :t ORDER BY a.createdAt DESC")
                .setParameter("t", tenantId).setMaxResults(6).getResultList();
        for (Object[] r : latestAppts) {
            Map<String, Object> act = new LinkedHashMap<>();
            act.put("title", r[1] + " " + r[2] + " — Dr. " + r[3]);
            act.put("meta", "Appointment " + ((AppointmentStatus) r[4]).name().replace("_", " "));
            act.put("time", r[6] != null ? r[6].toString() : (r[5] != null ? r[5].toString() : ""));
            act.put("tone", r[4] == AppointmentStatus.COMPLETED ? "success" : (r[4] == AppointmentStatus.CANCELLED ? "danger" : "info"));
            recentActivities.add(act);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalPatients", totalPatients);
        kpis.put("newPatientsInRange", newPatientsInRange);
        kpis.put("newPatientsToday", newPatientsToday);
        kpis.put("revenueInRange", revenueInRange);
        kpis.put("revenueToday", revenueToday);
        kpis.put("outstandingBalance", outstandingBalance);
        kpis.put("appointmentsInRange", totalAppts);
        kpis.put("todayAppointments", todayAppts);
        kpis.put("completionRate", pct(completedAppts, totalAppts));
        kpis.put("cancelledAppointments", cancelledAppts);
        kpis.put("activeAdmissions", activeAdmissions);
        kpis.put("admissionsInRange", admissionsInRange);
        kpis.put("dischargesInRange", dischargesInRange);
        kpis.put("occupiedBeds", occupiedBeds);
        kpis.put("totalBeds", totalBeds);
        kpis.put("occupancyRate", pct(occupiedBeds, totalBeds));
        kpis.put("activeDoctors", activeDoctors);
        kpis.put("activeStaff", activeStaff);
        kpis.put("pendingDiscounts", pendingDiscounts);

        Map<String, Object> res = baseMeta(tenantId, "ADMIN", start, end);
        res.put("kpis", kpis);
        res.put("appointmentTrend", buildDailySeries(start, end, apptDailyMap, "value"));
        res.put("revenueTrend", buildDailySeries(start, end, revDailyMap, "value"));
        res.put("appointmentStatus", apptStatusBreakdown);
        res.put("departmentPerformance", departmentPerformance);
        res.put("bedBreakdown", bedBreakdown);
        res.put("wardOccupancy", wardOccupancy(tenantId));
        res.put("alerts", alerts);
        res.put("recentActivities", recentActivities);
        res.put("dataNotes", List.of("Operating expenses are not yet tracked in the database schema; revenue reflects recorded payments."));
        return res;
    }

    // ─── 2. RECEPTIONIST DASHBOARD ───────────────────────────────────────────

    public Map<String, Object> getReceptionistDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 7);
        LocalDate start = range[0], end = range[1];
        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();
        LocalDateTime startDt = start.atStartOfDay();
        LocalDateTime endDt = end.plusDays(1).atStartOfDay();

        long registrationsInRange = lng(em.createQuery(
                "SELECT COUNT(p) FROM Patient p WHERE p.tenantId = :t AND p.registeredAt >= :s AND p.registeredAt < :e")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        long registrationsToday = lng(em.createQuery(
                "SELECT COUNT(p) FROM Patient p WHERE p.tenantId = :t AND p.registeredAt >= :s AND p.registeredAt < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());

        @SuppressWarnings("unchecked")
        List<Object[]> todayRows = em.createQuery(
                "SELECT a.status, COUNT(a) FROM Appointment a WHERE a.tenantId = :t AND a.appointmentDate = :d GROUP BY a.status")
                .setParameter("t", tenantId).setParameter("d", today).getResultList();
        Map<String, Long> todayStatus = new LinkedHashMap<>();
        long todayTotal = 0, waitingQueue = 0, inProgress = 0, completed = 0, booked = 0;
        for (Object[] r : todayRows) {
            AppointmentStatus st = (AppointmentStatus) r[0];
            long c = lng(r[1]);
            todayStatus.put(st.name(), c);
            todayTotal += c;
            if (st == AppointmentStatus.CHECKED_IN || st == AppointmentStatus.RECALLED) waitingQueue += c;
            else if (st == AppointmentStatus.IN_PROGRESS) inProgress += c;
            else if (st == AppointmentStatus.COMPLETED) completed += c;
            else if (st == AppointmentStatus.BOOKED) booked += c;
        }

        BigDecimal collectedToday = bd(em.createQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());
        long pendingBillsCount = lng(em.createQuery(
                "SELECT COUNT(b) FROM Billing b WHERE b.tenantId = :t AND b.paymentStatus IN (:st)")
                .setParameter("t", tenantId).setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL)).getSingleResult());
        BigDecimal pendingBillsAmount = bd(em.createQuery(
                "SELECT COALESCE(SUM(b.netAmount - b.paidAmount), 0) FROM Billing b WHERE b.tenantId = :t AND b.paymentStatus IN (:st)")
                .setParameter("t", tenantId).setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL)).getSingleResult());

        // Registration trend
        @SuppressWarnings("unchecked")
        List<Object[]> regRows = em.createQuery(
                "SELECT FUNCTION('DATE', p.registeredAt), COUNT(p) FROM Patient p " +
                "WHERE p.tenantId = :t AND p.registeredAt >= :s AND p.registeredAt < :e GROUP BY FUNCTION('DATE', p.registeredAt)")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getResultList();
        Map<LocalDate, BigDecimal> regDaily = new HashMap<>();
        for (Object[] r : regRows) {
            LocalDate d = toLocalDate(r[0]);
            if (d != null) regDaily.put(d, BigDecimal.valueOf(lng(r[1])));
        }

        // Active queue snapshot (today)
        @SuppressWarnings("unchecked")
        List<Object[]> queueRows = em.createQuery(
                "SELECT a.id, a.tokenNumber, p.id, p.firstName, p.lastName, u.fullName, a.status, a.appointmentTime " +
                "FROM Appointment a JOIN a.patient p JOIN a.doctor d JOIN d.user u " +
                "WHERE a.tenantId = :t AND a.appointmentDate = :d AND a.status IN (:st) " +
                "ORDER BY a.tokenNumber ASC, a.appointmentTime ASC")
                .setParameter("t", tenantId).setParameter("d", today)
                .setParameter("st", List.of(AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS, AppointmentStatus.RECALLED, AppointmentStatus.BOOKED))
                .setMaxResults(10).getResultList();
        List<Map<String, Object>> queueSnapshot = new ArrayList<>();
        for (Object[] r : queueRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("appointmentId", r[0]);
            m.put("tokenNumber", r[1]);
            m.put("patientId", r[2]);
            m.put("patientName", r[3] + " " + r[4]);
            m.put("doctorName", r[5]);
            m.put("status", ((AppointmentStatus) r[6]).name());
            m.put("time", r[7] != null ? r[7].toString() : "");
            queueSnapshot.add(m);
        }

        // Pending unpaid bills snapshot
        @SuppressWarnings("unchecked")
        List<Object[]> billRows = em.createQuery(
                "SELECT b.id, b.invoiceNumber, p.firstName, p.lastName, b.netAmount, b.paidAmount, b.paymentStatus, b.createdAt " +
                "FROM Billing b JOIN b.patient p WHERE b.tenantId = :t AND b.paymentStatus IN (:st) " +
                "ORDER BY b.createdAt DESC")
                .setParameter("t", tenantId).setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL))
                .setMaxResults(8).getResultList();
        List<Map<String, Object>> pendingBills = new ArrayList<>();
        for (Object[] r : billRows) {
            BigDecimal net = bd(r[4]), paid = bd(r[5]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("invoiceNumber", r[1]);
            m.put("patientName", r[2] + " " + r[3]);
            m.put("balanceDue", net.subtract(paid).max(BigDecimal.ZERO));
            m.put("status", ((PaymentStatus) r[6]).name());
            m.put("createdAt", r[7] != null ? r[7].toString() : "");
            pendingBills.add(m);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("registrationsToday", registrationsToday);
        kpis.put("registrationsInRange", registrationsInRange);
        kpis.put("todayAppointments", todayTotal);
        kpis.put("waitingQueue", waitingQueue);
        kpis.put("bookedPending", booked);
        kpis.put("inProgress", inProgress);
        kpis.put("completedToday", completed);
        kpis.put("collectedToday", collectedToday);
        kpis.put("pendingBillsCount", pendingBillsCount);
        kpis.put("pendingBillsAmount", pendingBillsAmount);

        Map<String, Object> res = baseMeta(tenantId, "RECEPTIONIST", start, end);
        res.put("kpis", kpis);
        res.put("todayStatus", todayStatus);
        res.put("registrationTrend", buildDailySeries(start, end, regDaily, "value"));
        res.put("queueSnapshot", queueSnapshot);
        res.put("pendingBills", pendingBills);
        return res;
    }

    // ─── 3. DOCTOR DASHBOARD ─────────────────────────────────────────────────

    public Map<String, Object> getDoctorDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 14);
        LocalDate start = range[0], end = range[1];
        LocalDate today = LocalDate.now();
        LocalDateTime startDt = start.atStartOfDay();
        LocalDateTime endDt = end.plusDays(1).atStartOfDay();

        // Derive authenticated doctor from SecurityContext — never accept doctorId from client
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String email = auth != null ? auth.getName() : null;
        Doctor doctor = null;
        if (email != null) {
            Optional<User> userOpt = userRepository.findByEmail(email);
            if (userOpt.isPresent()) {
                doctor = doctorRepository.findByUserIdAndTenantId(userOpt.get().getId(), tenantId).orElse(null);
            }
        }

        if (doctor == null) {
            Map<String, Object> empty = baseMeta(tenantId, "DOCTOR", start, end);
            empty.put("hasDoctorProfile", false);
            empty.put("kpis", Map.of(
                    "todayConsultations", 0, "waitingQueue", 0, "completedInRange", 0,
                    "prescriptionsInRange", 0, "pendingFollowUps", 0, "pendingLabReports", 0));
            empty.put("consultationTrend", List.of());
            empty.put("todayQueue", List.of());
            empty.put("upcomingFollowUps", List.of());
            empty.put("recentPrescriptions", List.of());
            empty.put("labReports", List.of());
            empty.put("statusBreakdown", Map.of());
            empty.put("dataNotes", List.of("No doctor profile is linked to this account."));
            return empty;
        }

        Long docId = doctor.getId();

        @SuppressWarnings("unchecked")
        List<Object[]> todayRows = em.createQuery(
                "SELECT a.status, COUNT(a) FROM Appointment a WHERE a.tenantId = :t AND a.doctor.id = :doc AND a.appointmentDate = :d GROUP BY a.status")
                .setParameter("t", tenantId).setParameter("doc", docId).setParameter("d", today).getResultList();
        long todayTotal = 0, waitingQueue = 0, completedToday = 0;
        Map<String, Long> statusBreakdown = new LinkedHashMap<>();
        for (Object[] r : todayRows) {
            AppointmentStatus st = (AppointmentStatus) r[0];
            long c = lng(r[1]);
            statusBreakdown.put(st.name(), c);
            todayTotal += c;
            if (st == AppointmentStatus.CHECKED_IN || st == AppointmentStatus.RECALLED || st == AppointmentStatus.IN_PROGRESS) waitingQueue += c;
            if (st == AppointmentStatus.COMPLETED) completedToday += c;
        }

        long completedInRange = lng(em.createQuery(
                "SELECT COUNT(a) FROM Appointment a WHERE a.tenantId = :t AND a.doctor.id = :doc " +
                "AND a.appointmentDate BETWEEN :s AND :e AND a.status = :comp")
                .setParameter("t", tenantId).setParameter("doc", docId)
                .setParameter("s", start).setParameter("e", end).setParameter("comp", AppointmentStatus.COMPLETED).getSingleResult());

        long prescriptionsInRange = lng(em.createQuery(
                "SELECT COUNT(pr) FROM Prescription pr JOIN pr.diagnosis d " +
                "WHERE d.tenantId = :t AND d.doctor.id = :doc AND d.createdAt >= :s AND d.createdAt < :e")
                .setParameter("t", tenantId).setParameter("doc", docId).setParameter("s", startDt).setParameter("e", endDt).getSingleResult());

        long pendingFollowUps = lng(em.createQuery(
                "SELECT COUNT(d) FROM Diagnosis d WHERE d.tenantId = :t AND d.doctor.id = :doc AND d.followUpDate >= :d")
                .setParameter("t", tenantId).setParameter("doc", docId).setParameter("d", today).getSingleResult());

        long pendingLabReports = lng(em.createQuery(
                "SELECT COUNT(lt) FROM LabTest lt JOIN lt.labPrescription lp " +
                "WHERE lt.tenantId = :t AND lp.doctor.id = :doc AND lt.status IN (:st)")
                .setParameter("t", tenantId).setParameter("doc", docId)
                .setParameter("st", List.of(TestStatus.PENDING, TestStatus.IN_PROGRESS)).getSingleResult());

        // Daily consultation trend
        @SuppressWarnings("unchecked")
        List<Object[]> dailyRows = em.createQuery(
                "SELECT a.appointmentDate, COUNT(a) FROM Appointment a " +
                "WHERE a.tenantId = :t AND a.doctor.id = :doc AND a.appointmentDate BETWEEN :s AND :e " +
                "GROUP BY a.appointmentDate ORDER BY a.appointmentDate")
                .setParameter("t", tenantId).setParameter("doc", docId)
                .setParameter("s", start).setParameter("e", end).getResultList();
        Map<LocalDate, BigDecimal> dailyMap = new HashMap<>();
        for (Object[] r : dailyRows) dailyMap.put((LocalDate) r[0], BigDecimal.valueOf(lng(r[1])));

        // Today's patient queue
        @SuppressWarnings("unchecked")
        List<Object[]> queueRows = em.createQuery(
                "SELECT a.id, a.tokenNumber, p.id, p.firstName, p.lastName, a.status, a.appointmentTime, a.type " +
                "FROM Appointment a JOIN a.patient p WHERE a.tenantId = :t AND a.doctor.id = :doc AND a.appointmentDate = :d " +
                "ORDER BY CASE WHEN a.status = :inp THEN 0 WHEN a.status = :chk THEN 1 WHEN a.status = :bkd THEN 2 ELSE 3 END, a.tokenNumber ASC")
                .setParameter("t", tenantId).setParameter("doc", docId).setParameter("d", today)
                .setParameter("inp", AppointmentStatus.IN_PROGRESS).setParameter("chk", AppointmentStatus.CHECKED_IN)
                .setParameter("bkd", AppointmentStatus.BOOKED).setMaxResults(10).getResultList();
        List<Map<String, Object>> todayQueue = new ArrayList<>();
        for (Object[] r : queueRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("appointmentId", r[0]);
            m.put("tokenNumber", r[1]);
            m.put("patientId", r[2]);
            m.put("patientName", r[3] + " " + r[4]);
            m.put("status", ((AppointmentStatus) r[5]).name());
            m.put("time", r[6] != null ? r[6].toString() : "");
            m.put("type", r[7] != null ? r[7].toString() : "");
            todayQueue.add(m);
        }

        // Upcoming follow-ups
        @SuppressWarnings("unchecked")
        List<Object[]> followRows = em.createQuery(
                "SELECT d.id, p.id, p.firstName, p.lastName, d.diagnosis, d.followUpDate " +
                "FROM Diagnosis d JOIN d.appointment a JOIN a.patient p " +
                "WHERE d.tenantId = :t AND d.doctor.id = :doc AND d.followUpDate >= :d ORDER BY d.followUpDate ASC")
                .setParameter("t", tenantId).setParameter("doc", docId).setParameter("d", today)
                .setMaxResults(8).getResultList();
        List<Map<String, Object>> upcomingFollowUps = new ArrayList<>();
        for (Object[] r : followRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("diagnosisId", r[0]);
            m.put("patientId", r[1]);
            m.put("patientName", r[2] + " " + r[3]);
            m.put("diagnosis", r[4]);
            m.put("followUpDate", r[5].toString());
            upcomingFollowUps.add(m);
        }

        // Recent prescriptions
        @SuppressWarnings("unchecked")
        List<Object[]> rxRows = em.createQuery(
                "SELECT pr.id, p.id, p.firstName, p.lastName, COALESCE(m.name, pr.customMedicineName), pr.dosage, pr.frequency, pr.durationDays, d.createdAt " +
                "FROM Prescription pr JOIN pr.diagnosis d JOIN d.appointment a JOIN a.patient p LEFT JOIN pr.medicine m " +
                "WHERE d.tenantId = :t AND d.doctor.id = :doc ORDER BY d.createdAt DESC")
                .setParameter("t", tenantId).setParameter("doc", docId).setMaxResults(8).getResultList();
        List<Map<String, Object>> recentPrescriptions = new ArrayList<>();
        for (Object[] r : rxRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("patientId", r[1]);
            m.put("patientName", r[2] + " " + r[3]);
            m.put("medicine", r[4]);
            m.put("dosage", r[5]);
            m.put("frequency", r[6]);
            m.put("durationDays", r[7]);
            m.put("createdAt", r[8] != null ? r[8].toString() : "");
            recentPrescriptions.add(m);
        }

        // Recent lab orders/reports
        @SuppressWarnings("unchecked")
        List<Object[]> labRows = em.createQuery(
                "SELECT lt.id, p.firstName, p.lastName, ls.serviceName, lt.status, lt.testDate " +
                "FROM LabTest lt JOIN lt.labPrescription lp JOIN lp.patient p JOIN lt.labService ls " +
                "WHERE lt.tenantId = :t AND lp.doctor.id = :doc ORDER BY lt.createdAt DESC")
                .setParameter("t", tenantId).setParameter("doc", docId).setMaxResults(8).getResultList();
        List<Map<String, Object>> labReports = new ArrayList<>();
        for (Object[] r : labRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("patientName", r[1] + " " + r[2]);
            m.put("testName", r[3]);
            m.put("status", ((TestStatus) r[4]).name());
            m.put("testDate", r[5] != null ? r[5].toString() : "");
            labReports.add(m);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("todayConsultations", todayTotal);
        kpis.put("completedToday", completedToday);
        kpis.put("waitingQueue", waitingQueue);
        kpis.put("completedInRange", completedInRange);
        kpis.put("prescriptionsInRange", prescriptionsInRange);
        kpis.put("pendingFollowUps", pendingFollowUps);
        kpis.put("pendingLabReports", pendingLabReports);

        Map<String, Object> res = baseMeta(tenantId, "DOCTOR", start, end);
        res.put("hasDoctorProfile", true);
        res.put("doctorName", doctor.getUser() != null ? doctor.getUser().getFullName() : "");
        res.put("kpis", kpis);
        res.put("statusBreakdown", statusBreakdown);
        res.put("consultationTrend", buildDailySeries(start, end, dailyMap, "value"));
        res.put("todayQueue", todayQueue);
        res.put("upcomingFollowUps", upcomingFollowUps);
        res.put("recentPrescriptions", recentPrescriptions);
        res.put("labReports", labReports);
        return res;
    }

    // ─── 4. NURSE DASHBOARD ──────────────────────────────────────────────────

    public Map<String, Object> getNurseDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 7);
        LocalDate start = range[0], end = range[1];
        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();

        long activeAdmissions = lng(em.createQuery(
                "SELECT COUNT(a) FROM IpdAdmission a WHERE a.tenantId = :t AND a.status = :st")
                .setParameter("t", tenantId).setParameter("st", AdmissionStatus.ADMITTED).getSingleResult());
        long dischargeCleared = lng(em.createQuery(
                "SELECT COUNT(a) FROM IpdAdmission a WHERE a.tenantId = :t AND a.status = :st AND a.dischargeCleared = true")
                .setParameter("t", tenantId).setParameter("st", AdmissionStatus.ADMITTED).getSingleResult());

        long ipdVitalsToday = lng(em.createQuery(
                "SELECT COUNT(v) FROM VitalSign v WHERE v.tenantId = :t AND v.recordedAt >= :s AND v.recordedAt < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());
        long opdVitalsToday = lng(em.createQuery(
                "SELECT COUNT(v) FROM PatientVital v WHERE v.tenantId = :t AND v.recordedAt >= :s AND v.recordedAt < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());

        Map<String, Long> bedBreakdown = countBedsByStatus(tenantId);
        long totalBeds = bedBreakdown.values().stream().mapToLong(Long::longValue).sum();
        long occupiedBeds = bedBreakdown.getOrDefault(BedStatus.OCCUPIED.name(), 0L);
        long cleaningBeds = bedBreakdown.getOrDefault(BedStatus.CLEANING.name(), 0L);

        long pendingLabs = lng(em.createQuery(
                "SELECT COUNT(lt) FROM LabTest lt WHERE lt.tenantId = :t AND lt.status IN (:st)")
                .setParameter("t", tenantId).setParameter("st", List.of(TestStatus.PENDING, TestStatus.IN_PROGRESS)).getSingleResult());

        // Active IPD Patients with Ward/Room/Bed via current BedAllocation
        @SuppressWarnings("unchecked")
        List<Object[]> allocRows = em.createQuery(
                "SELECT a.id, p.id, p.firstName, p.lastName, w.name, r.roomNumber, b.id, b.bedNumber, u.fullName, a.admissionTime, a.dischargeCleared " +
                "FROM BedAllocation ba JOIN ba.admission a JOIN a.patient p JOIN ba.bed b JOIN b.room r JOIN r.ward w JOIN a.primaryDoctor d JOIN d.user u " +
                "WHERE ba.tenantId = :t AND ba.isCurrent = true AND a.status = :st " +
                "ORDER BY w.name ASC, b.bedNumber ASC")
                .setParameter("t", tenantId).setParameter("st", AdmissionStatus.ADMITTED)
                .setMaxResults(25).getResultList();

        // Fetch latest vital timestamp per active admission
        Map<Long, Object[]> latestVitalMap = new HashMap<>();
        if (!allocRows.isEmpty()) {
            List<Long> admIds = allocRows.stream().map(r -> (Long) r[0]).toList();
            @SuppressWarnings("unchecked")
            List<Object[]> vitalRows = em.createQuery(
                    "SELECT v.ipdAdmission.id, v.bpSystolic, v.bpDiastolic, v.heartRate, v.spO2, v.temperature, v.recordedAt " +
                    "FROM VitalSign v WHERE v.tenantId = :t AND v.ipdAdmission.id IN :ids ORDER BY v.recordedAt DESC")
                    .setParameter("t", tenantId).setParameter("ids", admIds).getResultList();
            for (Object[] vr : vitalRows) {
                latestVitalMap.putIfAbsent((Long) vr[0], vr);
            }
        }

        List<Map<String, Object>> assignedPatients = new ArrayList<>();
        List<Map<String, Object>> nursingTasks = new ArrayList<>();
        LocalDateTime vitalThreshold = LocalDateTime.now().minusHours(6);
        for (Object[] r : allocRows) {
            Long admId = (Long) r[0];
            String patName = r[2] + " " + r[3];
            Object[] v = latestVitalMap.get(admId);
            boolean vitalsOverdue = v == null || ((LocalDateTime) v[6]).isBefore(vitalThreshold);

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("admissionId", admId);
            m.put("patientId", r[1]);
            m.put("patientName", patName);
            m.put("ward", r[4]);
            m.put("room", r[5]);
            m.put("bedId", r[6]);
            m.put("bedNumber", r[7]);
            m.put("doctorName", r[8]);
            m.put("admissionTime", r[9] != null ? r[9].toString() : "");
            m.put("dischargeCleared", Boolean.TRUE.equals(r[10]));
            m.put("vitalsOverdue", vitalsOverdue);
            if (v != null) {
                m.put("latestBp", (v[1] != null && v[2] != null) ? (v[1] + "/" + v[2]) : null);
                m.put("latestPulse", v[3]);
                m.put("latestSpo2", v[4]);
                m.put("latestTemp", v[5]);
                m.put("lastVitalAt", v[6].toString());
            }
            assignedPatients.add(m);

            if (vitalsOverdue && nursingTasks.size() < 12) {
                nursingTasks.add(task("Record vitals — " + patName + " (" + r[4] + " / Bed " + r[7] + ")",
                        v == null ? "No vitals recorded yet" : "Last recorded > 6 hrs ago", "warning", "/ipd/dashboard/" + r[6]));
            }
            if (Boolean.TRUE.equals(r[10]) && nursingTasks.size() < 12) {
                nursingTasks.add(task("Prepare discharge — " + patName, "Cleared by Dr. " + r[8], "info", "/ipd/dashboard/" + r[6]));
            }
        }
        if (cleaningBeds > 0) {
            nursingTasks.add(task(cleaningBeds + " bed(s) awaiting cleaning & sanitation", "Mark ready in Bed Matrix", "info", "/ipd/beds"));
        }

        // Daily vitals trend
        @SuppressWarnings("unchecked")
        List<Object[]> vDailyRows = em.createQuery(
                "SELECT FUNCTION('DATE', v.recordedAt), COUNT(v) FROM VitalSign v " +
                "WHERE v.tenantId = :t AND v.recordedAt >= :s AND v.recordedAt < :e GROUP BY FUNCTION('DATE', v.recordedAt)")
                .setParameter("t", tenantId).setParameter("s", start.atStartOfDay()).setParameter("e", end.plusDays(1).atStartOfDay()).getResultList();
        Map<LocalDate, BigDecimal> vDailyMap = new HashMap<>();
        for (Object[] r : vDailyRows) {
            LocalDate d = toLocalDate(r[0]);
            if (d != null) vDailyMap.put(d, BigDecimal.valueOf(lng(r[1])));
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("admittedPatients", activeAdmissions);
        kpis.put("occupiedBeds", occupiedBeds);
        kpis.put("totalBeds", totalBeds);
        kpis.put("availableBeds", bedBreakdown.getOrDefault(BedStatus.AVAILABLE.name(), 0L));
        kpis.put("cleaningBeds", cleaningBeds);
        kpis.put("vitalsToday", ipdVitalsToday + opdVitalsToday);
        kpis.put("dischargeCleared", dischargeCleared);
        kpis.put("pendingLabs", pendingLabs);

        Map<String, Object> res = baseMeta(tenantId, "NURSE", start, end);
        res.put("kpis", kpis);
        res.put("bedBreakdown", bedBreakdown);
        res.put("wardOccupancy", wardOccupancy(tenantId));
        res.put("vitalsTrend", buildDailySeries(start, end, vDailyMap, "value"));
        res.put("assignedPatients", assignedPatients);
        res.put("nursingTasks", nursingTasks);
        res.put("dataNotes", List.of("Medication administration schedule (MAR) records are not yet stored in the database; tasks derive from live IPD vitals, discharge clearance, and bed status."));
        return res;
    }

    // ─── 5. ACCOUNTANT / FINANCE DASHBOARD ───────────────────────────────────

    public Map<String, Object> getAccountantDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 30);
        LocalDate start = range[0], end = range[1];
        LocalDate today = LocalDate.now();
        LocalDateTime startDt = start.atStartOfDay();
        LocalDateTime endDt = end.plusDays(1).atStartOfDay();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();

        BigDecimal collectionsInRange = bd(em.createQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        BigDecimal collectionsToday = bd(em.createQuery(
                "SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e")
                .setParameter("t", tenantId).setParameter("s", todayStart).setParameter("e", todayEnd).getSingleResult());
        BigDecimal billedInRange = bd(em.createQuery(
                "SELECT COALESCE(SUM(b.netAmount), 0) FROM Billing b WHERE b.tenantId = :t AND b.paymentStatus <> :c AND b.createdAt >= :s AND b.createdAt < :e")
                .setParameter("t", tenantId).setParameter("c", PaymentStatus.CANCELLED)
                .setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        BigDecimal discountsInRange = bd(em.createQuery(
                "SELECT COALESCE(SUM(b.discount), 0) FROM Billing b WHERE b.tenantId = :t AND b.paymentStatus <> :c AND b.createdAt >= :s AND b.createdAt < :e")
                .setParameter("t", tenantId).setParameter("c", PaymentStatus.CANCELLED)
                .setParameter("s", startDt).setParameter("e", endDt).getSingleResult());
        BigDecimal outstandingTotal = bd(em.createQuery(
                "SELECT COALESCE(SUM(b.netAmount - b.paidAmount), 0) FROM Billing b WHERE b.tenantId = :t AND b.paymentStatus IN (:st)")
                .setParameter("t", tenantId).setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL)).getSingleResult());
        long pendingInvoices = lng(em.createQuery(
                "SELECT COUNT(b) FROM Billing b WHERE b.tenantId = :t AND b.paymentStatus IN (:st)")
                .setParameter("t", tenantId).setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL)).getSingleResult());
        long pendingDiscounts = lng(em.createQuery(
                "SELECT COUNT(b) FROM Billing b WHERE b.tenantId = :t AND b.discountApproved = false AND b.paymentStatus <> :c")
                .setParameter("t", tenantId).setParameter("c", PaymentStatus.CANCELLED).getSingleResult());
        long pendingPreAuths = lng(em.createQuery(
                "SELECT COUNT(pa) FROM PreAuthRequest pa WHERE pa.tenantId = :t AND pa.status IN (:st)")
                .setParameter("t", tenantId).setParameter("st", List.of(PreAuthStatus.SUBMITTED, PreAuthStatus.QUERY_RAISED, PreAuthStatus.DRAFT)).getSingleResult());

        // Invoice status breakdown
        @SuppressWarnings("unchecked")
        List<Object[]> invStatusRows = em.createQuery(
                "SELECT b.paymentStatus, COUNT(b) FROM Billing b WHERE b.tenantId = :t AND b.createdAt >= :s AND b.createdAt < :e GROUP BY b.paymentStatus")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getResultList();
        Map<String, Long> invoiceStatus = new LinkedHashMap<>();
        for (Object[] r : invStatusRows) invoiceStatus.put(((PaymentStatus) r[0]).name(), lng(r[1]));

        // Payment method breakdown
        @SuppressWarnings("unchecked")
        List<Object[]> methodRows = em.createQuery(
                "SELECT p.method, COALESCE(SUM(p.amount), 0) FROM Payment p " +
                "WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e GROUP BY p.method")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getResultList();
        List<Map<String, Object>> byMethod = new ArrayList<>();
        for (Object[] r : methodRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", r[0] != null ? ((PaymentMethod) r[0]).name() : "OTHER");
            m.put("amount", bd(r[1]));
            byMethod.add(m);
        }

        // Daily collection trend
        @SuppressWarnings("unchecked")
        List<Object[]> dailyRows = em.createQuery(
                "SELECT FUNCTION('DATE', p.timestamp), COALESCE(SUM(p.amount), 0) FROM Payment p " +
                "WHERE p.tenantId = :t AND p.timestamp >= :s AND p.timestamp < :e GROUP BY FUNCTION('DATE', p.timestamp)")
                .setParameter("t", tenantId).setParameter("s", startDt).setParameter("e", endDt).getResultList();
        Map<LocalDate, BigDecimal> dailyMap = new HashMap<>();
        for (Object[] r : dailyRows) {
            LocalDate d = toLocalDate(r[0]);
            if (d != null) dailyMap.put(d, bd(r[1]));
        }

        // Recent payments
        @SuppressWarnings("unchecked")
        List<Object[]> payRows = em.createQuery(
                "SELECT p.id, p.receiptNumber, pat.firstName, pat.lastName, p.amount, p.method, p.timestamp " +
                "FROM Payment p JOIN p.patient pat WHERE p.tenantId = :t ORDER BY p.timestamp DESC")
                .setParameter("t", tenantId).setMaxResults(10).getResultList();
        List<Map<String, Object>> recentPayments = new ArrayList<>();
        for (Object[] r : payRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("receiptNumber", r[1] != null ? r[1] : ("PAY-" + r[0]));
            m.put("patientName", r[2] + " " + r[3]);
            m.put("amount", bd(r[4]));
            m.put("method", r[5] != null ? ((PaymentMethod) r[5]).name() : "");
            m.put("timestamp", r[6] != null ? r[6].toString() : "");
            recentPayments.add(m);
        }

        // Highest outstanding invoices
        @SuppressWarnings("unchecked")
        List<Object[]> dueRows = em.createQuery(
                "SELECT b.id, b.invoiceNumber, pat.firstName, pat.lastName, b.netAmount, b.paidAmount, b.paymentStatus, b.createdAt " +
                "FROM Billing b JOIN b.patient pat WHERE b.tenantId = :t AND b.paymentStatus IN (:st) " +
                "ORDER BY (b.netAmount - b.paidAmount) DESC")
                .setParameter("t", tenantId).setParameter("st", List.of(PaymentStatus.PENDING, PaymentStatus.PARTIAL))
                .setMaxResults(10).getResultList();
        List<Map<String, Object>> topOutstanding = new ArrayList<>();
        for (Object[] r : dueRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("invoiceNumber", r[1]);
            m.put("patientName", r[2] + " " + r[3]);
            m.put("netAmount", bd(r[4]));
            m.put("balanceDue", bd(r[4]).subtract(bd(r[5])).max(BigDecimal.ZERO));
            m.put("status", ((PaymentStatus) r[6]).name());
            m.put("createdAt", r[7] != null ? r[7].toString() : "");
            topOutstanding.add(m);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("collectionsInRange", collectionsInRange);
        kpis.put("collectionsToday", collectionsToday);
        kpis.put("billedInRange", billedInRange);
        kpis.put("discountsInRange", discountsInRange);
        kpis.put("outstandingTotal", outstandingTotal);
        kpis.put("pendingInvoices", pendingInvoices);
        kpis.put("pendingDiscounts", pendingDiscounts);
        kpis.put("pendingPreAuths", pendingPreAuths);

        Map<String, Object> res = baseMeta(tenantId, "ACCOUNTANT", start, end);
        res.put("kpis", kpis);
        res.put("collectionTrend", buildDailySeries(start, end, dailyMap, "value"));
        res.put("byMethod", byMethod);
        res.put("invoiceStatus", invoiceStatus);
        res.put("recentPayments", recentPayments);
        res.put("topOutstanding", topOutstanding);
        res.put("dataNotes", List.of("Dedicated Expense and Refund ledgers are not yet present in the database schema."));
        return res;
    }

    // ─── 6. PHARMACIST DASHBOARD ─────────────────────────────────────────────

    public Map<String, Object> getPharmacistDashboard(int expiryDays) {
        Long tenantId = requireTenantId();
        LocalDate today = LocalDate.now();
        int safeExpiryDays = Math.max(7, Math.min(expiryDays, 365));
        LocalDate expiryCutoff = today.plusDays(safeExpiryDays);
        LocalDate start = today.minusDays(29);

        long totalMedicines = lng(em.createQuery("SELECT COUNT(m) FROM Medicine m WHERE m.isActive = true").getSingleResult());
        long totalBatches = lng(em.createQuery("SELECT COUNT(mi) FROM MedicineInventory mi").getSingleResult());
        long totalUnits = lng(em.createQuery("SELECT COALESCE(SUM(mi.quantity), 0) FROM MedicineInventory mi").getSingleResult());
        long outOfStock = lng(em.createQuery("SELECT COUNT(mi) FROM MedicineInventory mi WHERE mi.quantity <= 0").getSingleResult());
        long lowStock = lng(em.createQuery("SELECT COUNT(mi) FROM MedicineInventory mi WHERE mi.quantity > 0 AND mi.quantity <= 20").getSingleResult());
        long expired = lng(em.createQuery("SELECT COUNT(mi) FROM MedicineInventory mi WHERE mi.expiryDate < :d")
                .setParameter("d", today).getSingleResult());
        long expiringSoon = lng(em.createQuery("SELECT COUNT(mi) FROM MedicineInventory mi WHERE mi.expiryDate >= :d AND mi.expiryDate <= :c")
                .setParameter("d", today).setParameter("c", expiryCutoff).getSingleResult());

        long recentRxCount = lng(em.createQuery(
                "SELECT COUNT(pr) FROM Prescription pr JOIN pr.diagnosis d WHERE d.tenantId = :t AND d.createdAt >= :s")
                .setParameter("t", tenantId).setParameter("s", start.atStartOfDay()).getSingleResult());

        // Category distribution
        @SuppressWarnings("unchecked")
        List<Object[]> catRows = em.createQuery(
                "SELECT COALESCE(m.category, 'Uncategorized'), COUNT(m) FROM Medicine m WHERE m.isActive = true " +
                "GROUP BY m.category ORDER BY COUNT(m) DESC").setMaxResults(8).getResultList();
        List<Map<String, Object>> byCategory = new ArrayList<>();
        for (Object[] r : catRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", r[0]);
            m.put("count", lng(r[1]));
            byCategory.add(m);
        }

        long healthy = Math.max(0L, totalBatches - outOfStock - lowStock);
        Map<String, Long> stockHealth = new LinkedHashMap<>();
        stockHealth.put("HEALTHY", healthy);
        stockHealth.put("LOW_STOCK", lowStock);
        stockHealth.put("OUT_OF_STOCK", outOfStock);
        stockHealth.put("EXPIRED", expired);

        // Low-stock alerts
        @SuppressWarnings("unchecked")
        List<MedicineInventory> lowList = em.createQuery(
                "SELECT mi FROM MedicineInventory mi JOIN FETCH mi.medicine WHERE mi.quantity <= 20 ORDER BY mi.quantity ASC",
                MedicineInventory.class).setMaxResults(10).getResultList();
        List<Map<String, Object>> lowStockItems = lowList.stream().map(mi -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", mi.getId());
            m.put("medicineName", mi.getMedicine().getName());
            m.put("batchNumber", mi.getBatchNumber());
            m.put("quantity", mi.getQuantity());
            m.put("expiryDate", mi.getExpiryDate().toString());
            return m;
        }).toList();

        // Expiring alerts
        @SuppressWarnings("unchecked")
        List<MedicineInventory> expList = em.createQuery(
                "SELECT mi FROM MedicineInventory mi JOIN FETCH mi.medicine WHERE mi.expiryDate <= :c ORDER BY mi.expiryDate ASC",
                MedicineInventory.class).setParameter("c", expiryCutoff).setMaxResults(10).getResultList();
        List<Map<String, Object>> expiringItems = expList.stream().map(mi -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", mi.getId());
            m.put("medicineName", mi.getMedicine().getName());
            m.put("batchNumber", mi.getBatchNumber());
            m.put("quantity", mi.getQuantity());
            m.put("expiryDate", mi.getExpiryDate().toString());
            m.put("expired", mi.getExpiryDate().isBefore(today));
            return m;
        }).toList();

        // Recent tenant-scoped prescriptions
        @SuppressWarnings("unchecked")
        List<Object[]> rxRows = em.createQuery(
                "SELECT pr.id, p.firstName, p.lastName, u.fullName, COALESCE(m.name, pr.customMedicineName), pr.dosage, pr.frequency, pr.durationDays, d.createdAt " +
                "FROM Prescription pr JOIN pr.diagnosis d JOIN d.appointment a JOIN a.patient p JOIN d.doctor doc JOIN doc.user u LEFT JOIN pr.medicine m " +
                "WHERE d.tenantId = :t ORDER BY d.createdAt DESC")
                .setParameter("t", tenantId).setMaxResults(10).getResultList();
        List<Map<String, Object>> recentPrescriptions = new ArrayList<>();
        for (Object[] r : rxRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("patientName", r[1] + " " + r[2]);
            m.put("doctorName", r[3]);
            m.put("medicine", r[4]);
            m.put("dosage", r[5]);
            m.put("frequency", r[6]);
            m.put("durationDays", r[7]);
            m.put("createdAt", r[8] != null ? r[8].toString() : "");
            recentPrescriptions.add(m);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalMedicines", totalMedicines);
        kpis.put("totalBatches", totalBatches);
        kpis.put("totalUnits", totalUnits);
        kpis.put("lowStock", lowStock);
        kpis.put("outOfStock", outOfStock);
        kpis.put("expired", expired);
        kpis.put("expiringSoon", expiringSoon);
        kpis.put("recentPrescriptions", recentRxCount);

        Map<String, Object> res = baseMeta(tenantId, "PHARMACIST", start, today);
        res.put("expiryDays", safeExpiryDays);
        res.put("kpis", kpis);
        res.put("stockHealth", stockHealth);
        res.put("byCategory", byCategory);
        res.put("lowStockItems", lowStockItems);
        res.put("expiringItems", expiringItems);
        res.put("recentPrescriptions", recentPrescriptions);
        res.put("dataNotes", List.of("Medicine catalog and inventory tables are shared globally without tenant_id; prescriptions are strictly hospital-scoped. Dispensing log table is not yet implemented."));
        return res;
    }

    // ─── 7. LAB TECHNICIAN DASHBOARD ─────────────────────────────────────────

    public Map<String, Object> getLabDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 14);
        LocalDate start = range[0], end = range[1];
        LocalDate today = LocalDate.now();

        @SuppressWarnings("unchecked")
        List<Object[]> statusRows = em.createQuery(
                "SELECT lt.status, COUNT(lt), COALESCE(SUM(lt.billedPrice), 0) FROM LabTest lt " +
                "WHERE lt.tenantId = :t AND lt.testDate BETWEEN :s AND :e GROUP BY lt.status")
                .setParameter("t", tenantId).setParameter("s", start).setParameter("e", end).getResultList();
        Map<String, Long> statusBreakdown = new LinkedHashMap<>();
        long total = 0, pending = 0, inProgress = 0, completed = 0, cancelled = 0;
        BigDecimal labRevenue = BigDecimal.ZERO;
        for (Object[] r : statusRows) {
            TestStatus st = (TestStatus) r[0];
            long c = lng(r[1]);
            statusBreakdown.put(st.name(), c);
            total += c;
            if (st != TestStatus.CANCELLED) labRevenue = labRevenue.add(bd(r[2]));
            if (st == TestStatus.PENDING) pending += c;
            else if (st == TestStatus.IN_PROGRESS) inProgress += c;
            else if (st == TestStatus.COMPLETED) completed += c;
            else if (st == TestStatus.CANCELLED) cancelled += c;
        }

        long todayRequests = lng(em.createQuery(
                "SELECT COUNT(lt) FROM LabTest lt WHERE lt.tenantId = :t AND lt.testDate = :d")
                .setParameter("t", tenantId).setParameter("d", today).getSingleResult());

        // Daily trend
        @SuppressWarnings("unchecked")
        List<Object[]> dailyRows = em.createQuery(
                "SELECT lt.testDate, COUNT(lt) FROM LabTest lt WHERE lt.tenantId = :t AND lt.testDate BETWEEN :s AND :e " +
                "GROUP BY lt.testDate ORDER BY lt.testDate")
                .setParameter("t", tenantId).setParameter("s", start).setParameter("e", end).getResultList();
        Map<LocalDate, BigDecimal> dailyMap = new HashMap<>();
        for (Object[] r : dailyRows) dailyMap.put((LocalDate) r[0], BigDecimal.valueOf(lng(r[1])));

        // Top investigations
        @SuppressWarnings("unchecked")
        List<Object[]> topRows = em.createQuery(
                "SELECT ls.serviceName, COUNT(lt) FROM LabTest lt JOIN lt.labService ls " +
                "WHERE lt.tenantId = :t AND lt.testDate BETWEEN :s AND :e GROUP BY ls.serviceName ORDER BY COUNT(lt) DESC")
                .setParameter("t", tenantId).setParameter("s", start).setParameter("e", end)
                .setMaxResults(8).getResultList();
        List<Map<String, Object>> topInvestigations = new ArrayList<>();
        for (Object[] r : topRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", r[0]);
            m.put("count", lng(r[1]));
            topInvestigations.add(m);
        }

        // Pending / In-progress work queue
        @SuppressWarnings("unchecked")
        List<Object[]> queueRows = em.createQuery(
                "SELECT lt.id, p.firstName, p.lastName, ls.serviceName, lt.status, lt.testDate, lt.specimenBarcode, lt.createdAt " +
                "FROM LabTest lt JOIN lt.labPrescription lp JOIN lp.patient p JOIN lt.labService ls " +
                "WHERE lt.tenantId = :t AND lt.status IN (:st) ORDER BY lt.testDate ASC, lt.createdAt ASC")
                .setParameter("t", tenantId).setParameter("st", List.of(TestStatus.PENDING, TestStatus.IN_PROGRESS))
                .setMaxResults(12).getResultList();
        List<Map<String, Object>> workQueue = new ArrayList<>();
        for (Object[] r : queueRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("patientName", r[1] + " " + r[2]);
            m.put("testName", r[3]);
            m.put("status", ((TestStatus) r[4]).name());
            m.put("testDate", r[5] != null ? r[5].toString() : "");
            m.put("barcode", r[6]);
            workQueue.add(m);
        }

        // Recently completed
        @SuppressWarnings("unchecked")
        List<Object[]> doneRows = em.createQuery(
                "SELECT lt.id, p.firstName, p.lastName, ls.serviceName, lt.completedAt " +
                "FROM LabTest lt JOIN lt.labPrescription lp JOIN lp.patient p JOIN lt.labService ls " +
                "WHERE lt.tenantId = :t AND lt.status = :st ORDER BY lt.completedAt DESC")
                .setParameter("t", tenantId).setParameter("st", TestStatus.COMPLETED)
                .setMaxResults(8).getResultList();
        List<Map<String, Object>> recentlyCompleted = new ArrayList<>();
        for (Object[] r : doneRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r[0]);
            m.put("patientName", r[1] + " " + r[2]);
            m.put("testName", r[3]);
            m.put("completedAt", r[4] != null ? r[4].toString() : "");
            recentlyCompleted.add(m);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("todayRequests", todayRequests);
        kpis.put("totalInRange", total);
        kpis.put("pending", pending);
        kpis.put("inProgress", inProgress);
        kpis.put("completed", completed);
        kpis.put("cancelled", cancelled);
        kpis.put("completionRate", pct(completed, total - cancelled));
        kpis.put("labRevenue", labRevenue);

        Map<String, Object> res = baseMeta(tenantId, "LAB_STAFF", start, end);
        res.put("kpis", kpis);
        res.put("statusBreakdown", statusBreakdown);
        res.put("testTrend", buildDailySeries(start, end, dailyMap, "value"));
        res.put("topInvestigations", topInvestigations);
        res.put("workQueue", workQueue);
        res.put("recentlyCompleted", recentlyCompleted);
        return res;
    }

    // ─── 8. HR ADMIN DASHBOARD ───────────────────────────────────────────────

    public Map<String, Object> getHrDashboard(LocalDate startDate, LocalDate endDate) {
        Long tenantId = requireTenantId();
        LocalDate[] range = resolveDateRange(startDate, endDate, 30);
        LocalDate start = range[0], end = range[1];

        List<User> users = userRepository.findAllByTenantId(tenantId);
        long totalStaff = users.size();
        long activeStaff = users.stream().filter(u -> Boolean.TRUE.equals(u.getIsActive())).count();
        long inactiveStaff = totalStaff - activeStaff;

        Map<String, Long> byRole = new LinkedHashMap<>();
        for (User u : users) {
            if (u.getRoles() == null || u.getRoles().isEmpty()) {
                byRole.merge("UNASSIGNED", 1L, Long::sum);
            } else {
                for (var role : u.getRoles()) {
                    String label = role.getName().name().replace("ROLE_", "");
                    byRole.merge(label, 1L, Long::sum);
                }
            }
        }

        long totalDoctors = lng(em.createQuery(
                "SELECT COUNT(d) FROM Doctor d JOIN d.user u WHERE u.tenantId = :t")
                .setParameter("t", tenantId).getSingleResult());
        long totalReceptionists = lng(em.createQuery(
                "SELECT COUNT(r) FROM Receptionist r JOIN r.user u WHERE u.tenantId = :t")
                .setParameter("t", tenantId).getSingleResult());
        long totalDepartments = lng(em.createQuery(
                "SELECT COUNT(dep) FROM Department dep WHERE dep.tenantId = :t AND dep.isActive = true")
                .setParameter("t", tenantId).getSingleResult());
        long customRoles = lng(em.createQuery(
                "SELECT COUNT(cr) FROM CustomRole cr WHERE cr.tenantId = :t AND cr.active = true")
                .setParameter("t", tenantId).getSingleResult());

        // Doctors by Department
        @SuppressWarnings("unchecked")
        List<Object[]> deptRows = em.createQuery(
                "SELECT COALESCE(dep.name, 'Unassigned'), COUNT(d) FROM Doctor d JOIN d.user u LEFT JOIN d.department dep " +
                "WHERE u.tenantId = :t GROUP BY dep.name ORDER BY COUNT(d) DESC")
                .setParameter("t", tenantId).getResultList();
        List<Map<String, Object>> doctorsByDepartment = new ArrayList<>();
        for (Object[] r : deptRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", r[0]);
            m.put("count", lng(r[1]));
            doctorsByDepartment.add(m);
        }

        // Shifts distribution (from Receptionist entity)
        @SuppressWarnings("unchecked")
        List<Object[]> shiftRows = em.createQuery(
                "SELECT r.shift, COUNT(r) FROM Receptionist r JOIN r.user u WHERE u.tenantId = :t GROUP BY r.shift")
                .setParameter("t", tenantId).getResultList();
        Map<String, Long> byShift = new LinkedHashMap<>();
        for (Object[] r : shiftRows) {
            byShift.put(r[0] != null ? ((Shift) r[0]).name() : "UNASSIGNED", lng(r[1]));
        }

        // Recent staff joined
        List<Map<String, Object>> recentStaff = users.stream()
                .sorted(Comparator.comparing(User::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(10)
                .map(u -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", u.getId());
                    m.put("fullName", u.getFullName());
                    m.put("email", u.getEmail());
                    m.put("employeeId", u.getEmployeeId());
                    m.put("active", Boolean.TRUE.equals(u.getIsActive()));
                    m.put("roles", u.getRoles().stream().map(r -> r.getName().name().replace("ROLE_", "")).toList());
                    m.put("createdAt", u.getCreatedAt() != null ? u.getCreatedAt().toString() : "");
                    return m;
                }).toList();

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalStaff", totalStaff);
        kpis.put("activeStaff", activeStaff);
        kpis.put("inactiveStaff", inactiveStaff);
        kpis.put("totalDoctors", totalDoctors);
        kpis.put("totalReceptionists", totalReceptionists);
        kpis.put("totalDepartments", totalDepartments);
        kpis.put("customRoles", customRoles);

        Map<String, Object> res = baseMeta(tenantId, "HR_ADMIN", start, end);
        res.put("kpis", kpis);
        res.put("byRole", byRole);
        res.put("doctorsByDepartment", doctorsByDepartment);
        res.put("byShift", byShift);
        res.put("recentStaff", recentStaff);
        res.put("dataNotes", List.of("Attendance, Leave Requests, and Payroll tables are not yet present in the database schema; HR metrics reflect live staff, roles, departments, and shift assignments."));
        return res;
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private Map<String, Object> alert(String severity, String message, String route) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("severity", severity);
        m.put("message", message);
        m.put("route", route);
        return m;
    }

    private Map<String, Object> task(String title, String subtitle, String severity, String route) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("subtitle", subtitle);
        m.put("severity", severity);
        m.put("route", route);
        return m;
    }

    private LocalDate toLocalDate(Object val) {
        if (val == null) return null;
        if (val instanceof LocalDate ld) return ld;
        if (val instanceof java.sql.Date sd) return sd.toLocalDate();
        if (val instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().toLocalDate();
        try {
            return LocalDate.parse(val.toString().substring(0, 10));
        } catch (Exception e) {
            return null;
        }
    }
}
