package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.BedTransferLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BedTransferLogRepository extends JpaRepository<BedTransferLog, Long> {
    List<BedTransferLog> findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(Long admissionId, Long tenantId);
    Optional<BedTransferLog> findByIdAndTenantId(Long id, Long tenantId);
}
