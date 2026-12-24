package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.BillingItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BillingItemRepository extends JpaRepository<BillingItem, Long> {
    List<BillingItem> findByBillingId(Long billingId);
    Optional<BillingItem> findByIdempotencyKey(String idempotencyKey);
}
