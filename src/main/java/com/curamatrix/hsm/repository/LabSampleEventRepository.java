package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.LabSampleEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LabSampleEventRepository extends JpaRepository<LabSampleEvent, Long> {
    List<LabSampleEvent> findByLabTestIdAndTenantIdOrderByPerformedAtAsc(Long labTestId, Long tenantId);
    List<LabSampleEvent> findByDispatchBatchIdAndTenantIdOrderByPerformedAtDesc(Long batchId, Long tenantId);
}
