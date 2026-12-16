package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.CustomRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CustomRoleRepository extends JpaRepository<CustomRole, Long> {
    List<CustomRole> findByTenantIdOrderByNameAsc(Long tenantId);
    List<CustomRole> findByTenantIdAndActiveTrueOrderByNameAsc(Long tenantId);
    Optional<CustomRole> findByIdAndTenantId(Long id, Long tenantId);
    Optional<CustomRole> findByCodeAndTenantId(String code, Long tenantId);
}
