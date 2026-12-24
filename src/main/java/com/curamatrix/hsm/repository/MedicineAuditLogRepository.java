package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.MedicineAuditLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MedicineAuditLogRepository extends JpaRepository<MedicineAuditLog, Long> {
    List<MedicineAuditLog> findByTenantIdOrderByCreatedAtDesc(Long tenantId, Pageable pageable);
}
