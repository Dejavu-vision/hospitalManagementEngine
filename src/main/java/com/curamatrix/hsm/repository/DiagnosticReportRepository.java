package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DiagnosticReport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DiagnosticReportRepository extends JpaRepository<DiagnosticReport, Long> {
    List<DiagnosticReport> findByOrderIdAndTenantIdOrderByVersionDesc(Long orderId, Long tenantId);
    Optional<DiagnosticReport> findFirstByOrderIdAndTenantIdOrderByVersionDesc(Long orderId, Long tenantId);
    Optional<DiagnosticReport> findByIdAndTenantId(Long id, Long tenantId);
}
