package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.IpdBillingPolicy;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IpdBillingPolicyRepository extends JpaRepository<IpdBillingPolicy, Long> {
    Optional<IpdBillingPolicy> findByTenantId(Long tenantId);
}
