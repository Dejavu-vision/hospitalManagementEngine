package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.LabReportVersion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LabReportVersionRepository extends JpaRepository<LabReportVersion, Long> {
    List<LabReportVersion> findByLabTestIdAndTenantIdOrderByVersionNumberDesc(Long labTestId, Long tenantId);
    Optional<LabReportVersion> findByIdAndTenantId(Long id, Long tenantId);
    Optional<LabReportVersion> findTopByLabTestIdAndTenantIdOrderByVersionNumberDesc(Long labTestId, Long tenantId);
}
