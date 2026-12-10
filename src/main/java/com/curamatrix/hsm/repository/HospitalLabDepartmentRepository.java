package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.HospitalLabDepartment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface HospitalLabDepartmentRepository extends JpaRepository<HospitalLabDepartment, Long> {

    List<HospitalLabDepartment> findByTenantIdOrderByNameAsc(Long tenantId);

    List<HospitalLabDepartment> findByTenantIdAndActiveTrueOrderByNameAsc(Long tenantId);

    Optional<HospitalLabDepartment> findByIdAndTenantId(Long id, Long tenantId);

    Optional<HospitalLabDepartment> findByCodeAndTenantId(String code, Long tenantId);
}
