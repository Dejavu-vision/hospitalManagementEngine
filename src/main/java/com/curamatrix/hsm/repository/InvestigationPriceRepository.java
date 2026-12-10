package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationPrice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InvestigationPriceRepository extends JpaRepository<InvestigationPrice, Long> {

    List<InvestigationPrice> findByHospitalInvestigationIdAndTenantIdAndActiveTrue(Long hospitalInvestigationId, Long tenantId);

    Optional<InvestigationPrice> findFirstByHospitalInvestigationIdAndTenantIdAndPriceTypeAndActiveTrue(
            Long hospitalInvestigationId, Long tenantId, String priceType);

    List<InvestigationPrice> findByHospitalInvestigationIdInAndTenantIdAndActiveTrue(List<Long> investigationIds, Long tenantId);
}
