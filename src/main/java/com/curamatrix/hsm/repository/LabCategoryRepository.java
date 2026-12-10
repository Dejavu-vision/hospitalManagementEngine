package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.LabCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface LabCategoryRepository extends JpaRepository<LabCategory, Long> {

    @Query("SELECT c FROM LabCategory c WHERE c.tenantId IS NULL AND c.active = true ORDER BY c.displayOrder ASC, c.name ASC")
    List<LabCategory> findGlobalActive();

    @Query("SELECT c FROM LabCategory c WHERE c.tenantId IS NULL ORDER BY c.displayOrder ASC, c.name ASC")
    List<LabCategory> findAllGlobal();

    @Query("SELECT c FROM LabCategory c WHERE (c.tenantId IS NULL OR c.tenantId = :tenantId) AND c.active = true ORDER BY c.displayOrder ASC, c.name ASC")
    List<LabCategory> findVisibleActiveForTenant(@Param("tenantId") Long tenantId);

    @Query("SELECT c FROM LabCategory c WHERE (c.tenantId IS NULL OR c.tenantId = :tenantId) ORDER BY c.tenantId NULLS FIRST, c.displayOrder ASC, c.name ASC")
    List<LabCategory> findVisibleAllForTenant(@Param("tenantId") Long tenantId);

    Optional<LabCategory> findByCodeAndTenantIdIsNull(String code);

    Optional<LabCategory> findByCodeAndTenantId(String code, Long tenantId);

    Optional<LabCategory> findByIdAndTenantId(Long id, Long tenantId);

    Optional<LabCategory> findByIdAndTenantIdIsNull(Long id);
}
