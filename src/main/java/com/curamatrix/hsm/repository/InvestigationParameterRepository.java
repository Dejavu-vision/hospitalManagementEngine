package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationParameter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InvestigationParameterRepository extends JpaRepository<InvestigationParameter, Long> {

    Optional<InvestigationParameter> findByCodeAndTenantIdIsNull(String code);

    Optional<InvestigationParameter> findByCodeAndTenantId(String code, Long tenantId);

    @Query("SELECT p FROM InvestigationParameter p WHERE p.tenantId IS NULL AND p.active = true ORDER BY p.name ASC")
    List<InvestigationParameter> findGlobalActive();

    @Query("SELECT p FROM InvestigationParameter p WHERE (p.tenantId IS NULL OR p.tenantId = :tenantId) AND p.active = true ORDER BY p.name ASC")
    List<InvestigationParameter> findVisibleForTenant(@Param("tenantId") Long tenantId);
}
