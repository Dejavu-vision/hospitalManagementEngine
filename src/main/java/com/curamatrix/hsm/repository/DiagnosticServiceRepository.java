package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DiagnosticService;
import com.curamatrix.hsm.enums.DiagnosticDomain;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DiagnosticServiceRepository extends JpaRepository<DiagnosticService, Long> {
    List<DiagnosticService> findByTenantIdAndDomainOrderByNameAsc(Long tenantId, DiagnosticDomain domain);
    List<DiagnosticService> findByTenantIdOrderByDomainAscNameAsc(Long tenantId);
    List<DiagnosticService> findByTenantIdAndDomainAndActiveTrueOrderByNameAsc(Long tenantId, DiagnosticDomain domain);
    Optional<DiagnosticService> findByIdAndTenantId(Long id, Long tenantId);
    Optional<DiagnosticService> findByCodeIgnoreCaseAndTenantId(String code, Long tenantId);
    Optional<DiagnosticService> findByNameIgnoreCaseAndDomainAndTenantId(String name, DiagnosticDomain domain, Long tenantId);
}
