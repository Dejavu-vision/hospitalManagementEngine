package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.IpdPackage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface IpdPackageRepository extends JpaRepository<IpdPackage, Long> {
    List<IpdPackage> findByTenantIdOrderByNameAsc(Long tenantId);
    List<IpdPackage> findByTenantIdAndActiveTrueOrderByNameAsc(Long tenantId);
    Optional<IpdPackage> findByIdAndTenantId(Long id, Long tenantId);
    Optional<IpdPackage> findByCodeIgnoreCaseAndTenantId(String code, Long tenantId);
}
