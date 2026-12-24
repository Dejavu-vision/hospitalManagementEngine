package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DischargeClearance;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DischargeClearanceRepository extends JpaRepository<DischargeClearance, Long> {
    List<DischargeClearance> findByAdmissionIdAndTenantIdOrderByDepartmentAsc(Long admissionId, Long tenantId);
    Optional<DischargeClearance> findByAdmissionIdAndDepartmentAndTenantId(Long admissionId, String department, Long tenantId);
    long countByAdmissionIdAndTenantIdAndStatus(Long admissionId, Long tenantId, String status);
}
