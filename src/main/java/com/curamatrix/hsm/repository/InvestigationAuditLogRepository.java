package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationAuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InvestigationAuditLogRepository extends JpaRepository<InvestigationAuditLog, Long> {

    Page<InvestigationAuditLog> findByTenantIdOrderByCreatedAtDesc(Long tenantId, Pageable pageable);

    Page<InvestigationAuditLog> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, Long entityId, Pageable pageable);

    Page<InvestigationAuditLog> findByTenantIdIsNullOrderByCreatedAtDesc(Pageable pageable);
}
