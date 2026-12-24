package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.IpdBillingAuditLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface IpdBillingAuditLogRepository extends JpaRepository<IpdBillingAuditLog, Long> {
    List<IpdBillingAuditLog> findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(Long admissionId, Long tenantId, Pageable pageable);
    List<IpdBillingAuditLog> findByTenantIdOrderByCreatedAtDesc(Long tenantId, Pageable pageable);
}
