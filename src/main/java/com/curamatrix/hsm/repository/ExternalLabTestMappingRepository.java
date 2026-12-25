package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ExternalLabTestMapping;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExternalLabTestMappingRepository extends JpaRepository<ExternalLabTestMapping, Long> {
    List<ExternalLabTestMapping> findByTenantIdAndPartnerIdOrderByIdDesc(Long tenantId, Long partnerId);
    List<ExternalLabTestMapping> findByTenantIdAndLabServiceIdAndActiveTrueOrderByPrimaryDescIdAsc(Long tenantId, Long labServiceId);
    Optional<ExternalLabTestMapping> findByIdAndTenantId(Long id, Long tenantId);
    Optional<ExternalLabTestMapping> findByTenantIdAndPartnerIdAndLabServiceId(Long tenantId, Long partnerId, Long labServiceId);
}
