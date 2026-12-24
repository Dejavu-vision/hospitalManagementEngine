package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.BillingRefund;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BillingRefundRepository extends JpaRepository<BillingRefund, Long> {
    List<BillingRefund> findByAdmissionIdAndTenantIdOrderByCreatedAtDesc(Long admissionId, Long tenantId);
    List<BillingRefund> findByBillingIdAndTenantIdOrderByCreatedAtDesc(Long billingId, Long tenantId);
    Optional<BillingRefund> findByIdempotencyKey(String idempotencyKey);
}
