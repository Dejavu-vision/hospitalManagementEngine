package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DiagnosticAuditLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DiagnosticAuditLogRepository extends JpaRepository<DiagnosticAuditLog, Long> {
    List<DiagnosticAuditLog> findByTenantIdOrderByCreatedAtDesc(Long tenantId, Pageable pageable);
    List<DiagnosticAuditLog> findByTenantIdAndEntityTypeAndEntityIdOrderByCreatedAtDesc(Long tenantId, String entityType, Long entityId);
}
