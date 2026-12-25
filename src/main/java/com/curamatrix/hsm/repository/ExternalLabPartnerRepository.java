package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ExternalLabPartner;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExternalLabPartnerRepository extends JpaRepository<ExternalLabPartner, Long> {
    List<ExternalLabPartner> findByTenantIdOrderByNameAsc(Long tenantId);
    List<ExternalLabPartner> findByTenantIdAndActiveTrueOrderByNameAsc(Long tenantId);
    Optional<ExternalLabPartner> findByIdAndTenantId(Long id, Long tenantId);
    boolean existsByCodeAndTenantId(String code, Long tenantId);
}
