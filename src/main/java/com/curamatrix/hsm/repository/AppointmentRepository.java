package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.Appointment;
import com.curamatrix.hsm.enums.AppointmentStatus;
import com.curamatrix.hsm.enums.AppointmentType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public interface AppointmentRepository extends JpaRepository<Appointment, Long>, JpaSpecificationExecutor<Appointment> {
    
    Page<Appointment> findByAppointmentDate(LocalDate date, Pageable pageable);
    
    Optional<Appointment> findByIdAndTenantId(Long id, Long tenantId);
    
    Page<Appointment> findByDoctorIdAndAppointmentDate(Long doctorId, LocalDate date, Pageable pageable);
    
    Page<Appointment> findByPatientId(Long patientId, Pageable pageable);
    
    List<Appointment> findByPatientIdAndAppointmentDate(Long patientId, LocalDate appointmentDate);

    List<Appointment> findByPatientIdAndStatus(Long patientId, AppointmentStatus status);
    
    @Query("SELECT a FROM Appointment a WHERE a.doctor.id = :doctorId AND a.appointmentDate = :date " +
           "AND a.appointmentTime = :time AND a.tenantId = :tenantId AND a.status != 'CANCELLED'")
    Optional<Appointment> findByDoctorAndDateAndTime(@Param("doctorId") Long doctorId,
                                                      @Param("date") LocalDate date,
                                                      @Param("time") LocalTime time,
                                                      @Param("tenantId") Long tenantId);
    
    @Query("SELECT a FROM Appointment a WHERE a.doctor.id = :doctorId AND a.appointmentDate = :date " +
           "ORDER BY CASE WHEN a.type = 'WALK_IN' THEN a.tokenNumber ELSE 999999 END, a.appointmentTime")
    List<Appointment> findTodayQueueByDoctor(@Param("doctorId") Long doctorId, @Param("date") LocalDate date);
    
    @Query("SELECT MAX(a.tokenNumber) FROM Appointment a WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate = :date AND a.type = 'WALK_IN'")
    Integer findMaxTokenNumber(@Param("doctorId") Long doctorId, @Param("date") LocalDate date);
    
    @Query("SELECT MIN(a.tokenNumber) FROM Appointment a WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate = :date AND a.tenantId = :tenantId")
    Integer findMinTokenNumber(@Param("doctorId") Long doctorId, 
                               @Param("date") LocalDate date, 
                               @Param("tenantId") Long tenantId);

    @Query("SELECT MAX(a.tokenNumber) FROM Appointment a WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate = :date AND a.tenantId = :tenantId")
    Integer findMaxTokenNumber(@Param("doctorId") Long doctorId, 
                               @Param("date") LocalDate date, 
                               @Param("tenantId") Long tenantId);
    
    default Page<Appointment> findByFilters(Long tenantId,
                                            LocalDate date,
                                            Long doctorId,
                                            Long patientId,
                                            AppointmentStatus status,
                                            AppointmentType type,
                                            Pageable pageable) {
        return findAll((root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (tenantId != null) {
                predicates.add(cb.equal(root.get("tenantId"), tenantId));
            }
            if (date != null) {
                predicates.add(cb.equal(root.get("appointmentDate"), date));
            }
            if (doctorId != null) {
                predicates.add(cb.equal(root.get("doctor").get("id"), doctorId));
            }
            if (patientId != null) {
                predicates.add(cb.equal(root.get("patient").get("id"), patientId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (type != null) {
                predicates.add(cb.equal(root.get("type"), type));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        }, pageable);
    }

    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.doctor d JOIN FETCH d.user LEFT JOIN FETCH d.department " +
           "WHERE a.patient.id IN :patientIds AND a.tenantId = :tenantId " +
           "ORDER BY a.appointmentDate DESC, a.id DESC")
    List<Appointment> findRecentAppointmentsByPatientIds(
            @Param("patientIds") List<Long> patientIds,
            @Param("tenantId") Long tenantId);

    @Query("SELECT a.doctor.id, u.fullName, a.status, COUNT(a) FROM Appointment a " +
           "JOIN a.doctor d JOIN d.user u " +
           "WHERE a.tenantId = :tenantId AND a.appointmentDate >= :fromDate AND a.appointmentDate <= :toDate " +
           "GROUP BY a.doctor.id, u.fullName, a.status")
    List<Object[]> countDoctorStatusByDateRangeAndTenant(@Param("fromDate") LocalDate fromDate,
                                                         @Param("toDate") LocalDate toDate,
                                                         @Param("tenantId") Long tenantId);

    // All appointments for a tenant on a given date (for queue dashboard)
    // Uses JOIN FETCH to avoid N+1 lazy loading of patient, doctor, user, department
    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.patient " +
           "JOIN FETCH a.doctor d " +
           "JOIN FETCH d.user " +
           "LEFT JOIN FETCH d.department " +
           "WHERE a.appointmentDate = :date AND a.tenantId = :tenantId " +
           "ORDER BY a.doctor.id, a.tokenNumber, a.appointmentTime")
    List<Appointment> findAllByDateAndTenant(@Param("date") LocalDate date,
                                              @Param("tenantId") Long tenantId);

    // Count by status for dashboard stats
    @Query("SELECT a.status, COUNT(a) FROM Appointment a " +
           "WHERE a.appointmentDate = :date AND a.tenantId = :tenantId GROUP BY a.status")
    List<Object[]> countByStatusForDate(@Param("date") LocalDate date,
                                         @Param("tenantId") Long tenantId);

    // Patients in CHECKED_IN status with their check-in time (for wait-time alerts)
    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.patient " +
           "JOIN FETCH a.doctor d " +
           "JOIN FETCH d.user " +
           "LEFT JOIN FETCH d.department " +
           "WHERE a.appointmentDate = :date AND a.tenantId = :tenantId " +
           "AND a.status = 'CHECKED_IN' ORDER BY a.checkedInAt ASC")
    List<Appointment> findCheckedInByDateAndTenant(@Param("date") LocalDate date,
                                                    @Param("tenantId") Long tenantId);

    // Tenant-scoped patient visit history
    @Query("SELECT COUNT(a), MAX(a.appointmentDate) FROM Appointment a " +
           "WHERE a.patient.id = :patientId AND a.tenantId = :tenantId " +
           "AND a.status = 'COMPLETED'")
    List<Object[]> findVisitSummaryByPatient(@Param("patientId") Long patientId,
                                              @Param("tenantId") Long tenantId);

    // Tenant-scoped today queue per doctor — all statuses (for full day history in queue table)
    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.patient " +
           "JOIN FETCH a.doctor d " +
           "JOIN FETCH d.user " +
           "LEFT JOIN FETCH d.department " +
           "WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate = :date AND a.tenantId = :tenantId " +
           "ORDER BY CASE WHEN a.type = 'WALK_IN' THEN a.tokenNumber ELSE 999999 END, a.appointmentTime")
    List<Appointment> findTodayQueueByDoctorAndTenant(@Param("doctorId") Long doctorId,
                                                       @Param("date") LocalDate date,
                                                       @Param("tenantId") Long tenantId);

    @Query("SELECT a FROM Appointment a WHERE a.doctor.id = :doctorId AND a.appointmentDate = :date " +
           "AND a.tenantId = :tenantId AND a.status IN ('BOOKED', 'CHECKED_IN', 'IN_PROGRESS', 'ON_HOLD', 'RECALLED')")
    List<Appointment> findActiveByDoctorAndDateAndTenant(@Param("doctorId") Long doctorId,
                                                         @Param("date") LocalDate date,
                                                         @Param("tenantId") Long tenantId);

    // Doctor queue lengths for auto-assignment
    @Query("SELECT a.doctor.id, COUNT(a) FROM Appointment a " +
           "WHERE a.doctor.department.id = :deptId AND a.appointmentDate = :date " +
           "AND a.tenantId = :tenantId AND a.status IN ('BOOKED', 'CHECKED_IN', 'IN_PROGRESS', 'RECALLED') " +
           "GROUP BY a.doctor.id ORDER BY COUNT(a) ASC")
    List<Object[]> findQueueLengthsByDepartment(@Param("deptId") Long deptId,
                                                 @Param("date") LocalDate date,
                                                 @Param("tenantId") Long tenantId);

    // Tenant-wide queue lengths for all doctors (for composite booking context API)
    @Query("SELECT a.doctor.id, COUNT(a) FROM Appointment a " +
           "WHERE a.appointmentDate = :date AND a.tenantId = :tenantId " +
           "AND a.status IN ('BOOKED', 'CHECKED_IN', 'IN_PROGRESS', 'RECALLED') " +
           "GROUP BY a.doctor.id")
    List<Object[]> findQueueLengthsByTenant(@Param("date") LocalDate date,
                                            @Param("tenantId") Long tenantId);

    // Count remaining IN_PROGRESS appointments for a doctor excluding a given appointment
    @Query("SELECT COUNT(a) FROM Appointment a WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate = :date AND a.tenantId = :tenantId " +
           "AND a.status = 'IN_PROGRESS' AND a.id != :excludeId")
    Long countOtherInProgressByDoctor(@Param("doctorId") Long doctorId,
                                       @Param("date") LocalDate date,
                                       @Param("tenantId") Long tenantId,
                                       @Param("excludeId") Long excludeId);

    // Distinct patients who have had appointments with a specific doctor (tenant-scoped)
    @Query("SELECT DISTINCT a.patient FROM Appointment a WHERE a.doctor.id = :doctorId " +
           "AND a.tenantId = :tenantId ORDER BY a.patient.firstName, a.patient.lastName")
    List<com.curamatrix.hsm.entity.Patient> findDistinctPatientsByDoctor(
            @Param("doctorId") Long doctorId,
            @Param("tenantId") Long tenantId);

    // Most recent appointment date for a patient (for search result last visit date)
    @Query("SELECT a FROM Appointment a WHERE a.patient.id = :patientId AND a.tenantId = :tenantId " +
           "ORDER BY a.appointmentDate DESC")
    List<Appointment> findTopByPatientIdAndTenantIdOrderByAppointmentDateDesc(
            @Param("patientId") Long patientId,
            @Param("tenantId") Long tenantId,
            Pageable pageable);

    // Count BOOKED appointments for a doctor today (for queue length in response)
    @Query("SELECT COUNT(a) FROM Appointment a WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate = :date AND a.tenantId = :tenantId " +
           "AND a.status IN ('BOOKED', 'CHECKED_IN', 'IN_PROGRESS', 'RECALLED')")
    long countActiveByDoctorAndDate(@Param("doctorId") Long doctorId,
                                     @Param("date") LocalDate date,
                                     @Param("tenantId") Long tenantId);

    /**
     * Distinct patient IDs who had at least one appointment within a date range for a tenant.
     * Used by the Patients page date-range filter.
     */
    @Query("SELECT DISTINCT a.patient.id FROM Appointment a " +
           "WHERE a.tenantId = :tenantId " +
           "AND a.appointmentDate >= :fromDate " +
           "AND a.appointmentDate <= :toDate")
    List<Long> findDistinctPatientIdsByVisitDateRange(@Param("tenantId") Long tenantId,
                                                       @Param("fromDate") LocalDate fromDate,
                                                       @Param("toDate") LocalDate toDate);

    /**
     * Last visit date per patient for a list of patient IDs (used to enrich the patients table).
     * Returns Object[]{patientId, maxAppointmentDate}.
     */
    @Query("SELECT a.patient.id, MAX(a.appointmentDate) FROM Appointment a " +
           "WHERE a.patient.id IN :patientIds AND a.tenantId = :tenantId " +
           "GROUP BY a.patient.id")
    List<Object[]> findLastVisitDatesByPatientIds(@Param("patientIds") List<Long> patientIds,
                                                   @Param("tenantId") Long tenantId);

    @Query("SELECT a FROM Appointment a WHERE a.patient.id = :patientId AND a.tenantId = :tenantId")
    List<Appointment> findAllByPatientIdAndTenantId(@Param("patientId") Long patientId,
                                                    @Param("tenantId") Long tenantId);

    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.patient " +
           "JOIN FETCH a.doctor d " +
           "JOIN FETCH d.user " +
           "LEFT JOIN FETCH d.department " +
           "WHERE a.tenantId = :tenantId " +
           "AND a.appointmentDate <= :upToDate " +
           "AND a.status IN ('BOOKED', 'CHECKED_IN', 'IN_PROGRESS', 'ON_HOLD', 'RECALLED') " +
           "ORDER BY a.appointmentDate ASC, a.doctor.id, a.tokenNumber, a.appointmentTime")
    List<Appointment> findActiveByTenantUpToDate(@Param("upToDate") LocalDate upToDate,
                                                 @Param("tenantId") Long tenantId);

    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.patient " +
           "JOIN FETCH a.doctor d " +
           "JOIN FETCH d.user " +
           "LEFT JOIN FETCH d.department " +
           "WHERE a.appointmentDate >= :fromDate AND a.appointmentDate <= :toDate AND a.tenantId = :tenantId " +
           "ORDER BY a.doctor.id, a.tokenNumber, a.appointmentTime")
    List<Appointment> findAllByDateRangeAndTenant(@Param("fromDate") LocalDate fromDate,
                                                  @Param("toDate") LocalDate toDate,
                                                  @Param("tenantId") Long tenantId);

    @Query("SELECT a.status, COUNT(a) FROM Appointment a " +
           "WHERE a.appointmentDate >= :fromDate AND a.appointmentDate <= :toDate AND a.tenantId = :tenantId GROUP BY a.status")
    List<Object[]> countByStatusForDateRange(@Param("fromDate") LocalDate fromDate,
                                             @Param("toDate") LocalDate toDate,
                                             @Param("tenantId") Long tenantId);

    @Query("SELECT a FROM Appointment a " +
           "JOIN FETCH a.patient " +
           "JOIN FETCH a.doctor d " +
           "JOIN FETCH d.user " +
           "LEFT JOIN FETCH d.department " +
           "WHERE a.doctor.id = :doctorId " +
           "AND a.appointmentDate >= :fromDate AND a.appointmentDate <= :toDate AND a.tenantId = :tenantId " +
           "ORDER BY a.appointmentDate ASC, CASE WHEN a.type = 'WALK_IN' THEN a.tokenNumber ELSE 999999 END, a.appointmentTime")
    List<Appointment> findQueueByDoctorAndDateRangeAndTenant(@Param("doctorId") Long doctorId,
                                                             @Param("fromDate") LocalDate fromDate,
                                                             @Param("toDate") LocalDate toDate,
                                                             @Param("tenantId") Long tenantId);
}
