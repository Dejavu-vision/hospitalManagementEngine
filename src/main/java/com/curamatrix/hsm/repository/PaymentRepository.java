package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.Payment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {
    List<Payment> findAllByPatientIdAndTenantId(Long patientId, Long tenantId);
    List<Payment> findByBillingItemId(Long billingItemId);
    List<Payment> findAllByBillingIdAndTenantIdOrderByTimestampDesc(Long billingId, Long tenantId);
    Optional<Payment> findByIdempotencyKey(String idempotencyKey);
}
