package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ExternalLabVendorPayment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExternalLabVendorPaymentRepository extends JpaRepository<ExternalLabVendorPayment, Long> {
    List<ExternalLabVendorPayment> findByVendorInvoiceIdAndTenantIdOrderByPaymentDateDescIdDesc(Long vendorInvoiceId, Long tenantId);
}
