package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.WalkInTokenSequence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;

public interface WalkInTokenSequenceRepository extends JpaRepository<WalkInTokenSequence, Long> {

    @Modifying
    @Query(value = "INSERT INTO walk_in_token_sequence (appointment_date, tenant_id, doctor_id, last_token, counter, version) " +
                   "VALUES (:date, :tenantId, :doctorId, 0, 0, 0) " +
                   "ON CONFLICT (appointment_date, tenant_id, doctor_id) DO NOTHING",
           nativeQuery = true)
    void initIfAbsent(@Param("date") LocalDate date,
                      @Param("tenantId") Long tenantId,
                      @Param("doctorId") Long doctorId);

    @Query(value = "SELECT * FROM walk_in_token_sequence " +
                   "WHERE appointment_date = :date AND tenant_id = :tenantId AND doctor_id = :doctorId " +
                   "LIMIT 1 FOR UPDATE",
           nativeQuery = true)
    Optional<WalkInTokenSequence> findForUpdate(@Param("date") LocalDate date,
                                                @Param("tenantId") Long tenantId,
                                                @Param("doctorId") Long doctorId);
}
