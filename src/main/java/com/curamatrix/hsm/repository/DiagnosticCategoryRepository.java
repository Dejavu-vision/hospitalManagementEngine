package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DiagnosticCategory;
import com.curamatrix.hsm.enums.DiagnosticDomain;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DiagnosticCategoryRepository extends JpaRepository<DiagnosticCategory, Long> {
    List<DiagnosticCategory> findByTenantIdOrderByDomainAscDisplayOrderAscNameAsc(Long tenantId);
    List<DiagnosticCategory> findByTenantIdAndDomainOrderByDisplayOrderAscNameAsc(Long tenantId, DiagnosticDomain domain);
    Optional<DiagnosticCategory> findByIdAndTenantId(Long id, Long tenantId);
    Optional<DiagnosticCategory> findByCodeIgnoreCaseAndTenantId(String code, Long tenantId);
}
