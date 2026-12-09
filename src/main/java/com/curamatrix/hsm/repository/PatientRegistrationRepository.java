package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.PatientRegistration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PatientRegistrationRepository extends JpaRepository<PatientRegistration, Long> {
    
    Optional<PatientRegistration> findFirstByPatientIdAndTenantIdAndActiveTrueOrderByExpiresAtDesc(Long patientId, Long tenantId);

    @Query("SELECT pr FROM PatientRegistration pr WHERE pr.patient.id IN :patientIds " +
           "AND pr.tenantId = :tenantId AND pr.active = true ORDER BY pr.expiresAt DESC")
    List<PatientRegistration> findActiveByPatientIdsAndTenantId(
            @Param("patientIds") List<Long> patientIds,
            @Param("tenantId") Long tenantId);

    List<PatientRegistration> findByPatientIdAndTenantIdOrderByIssuedAtDesc(Long patientId, Long tenantId);
}
