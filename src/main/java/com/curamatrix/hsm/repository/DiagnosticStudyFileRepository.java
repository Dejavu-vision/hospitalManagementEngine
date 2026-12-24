package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DiagnosticStudyFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DiagnosticStudyFileRepository extends JpaRepository<DiagnosticStudyFile, Long> {
    List<DiagnosticStudyFile> findByOrderIdAndTenantIdOrderByUploadedAtDesc(Long orderId, Long tenantId);
    List<DiagnosticStudyFile> findByPatientIdAndTenantIdOrderByUploadedAtDesc(Long patientId, Long tenantId);
    Optional<DiagnosticStudyFile> findByIdAndTenantId(Long id, Long tenantId);
    long countByOrderIdAndTenantId(Long orderId, Long tenantId);
}
