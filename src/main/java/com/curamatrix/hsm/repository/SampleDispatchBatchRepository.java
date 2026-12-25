package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.SampleDispatchBatch;
import com.curamatrix.hsm.enums.DispatchBatchStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SampleDispatchBatchRepository extends JpaRepository<SampleDispatchBatch, Long> {
    List<SampleDispatchBatch> findByTenantIdOrderByCreatedAtDesc(Long tenantId);
    List<SampleDispatchBatch> findByTenantIdAndStatusOrderByCreatedAtDesc(Long tenantId, DispatchBatchStatus status);
    List<SampleDispatchBatch> findByTenantIdAndPartnerIdOrderByCreatedAtDesc(Long tenantId, Long partnerId);
    Optional<SampleDispatchBatch> findByIdAndTenantId(Long id, Long tenantId);
    long countByTenantId(Long tenantId);
}
