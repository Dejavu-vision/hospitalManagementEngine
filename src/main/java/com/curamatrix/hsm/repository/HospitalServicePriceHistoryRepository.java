package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.HospitalServicePriceHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface HospitalServicePriceHistoryRepository extends JpaRepository<HospitalServicePriceHistory, Long> {
    List<HospitalServicePriceHistory> findByHospitalServiceIdAndTenantIdOrderByChangedAtDesc(Long hospitalServiceId, Long tenantId);
    List<HospitalServicePriceHistory> findTop50ByTenantIdOrderByChangedAtDesc(Long tenantId);
}
