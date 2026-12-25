package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ExternalLabVendorInvoiceItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExternalLabVendorInvoiceItemRepository extends JpaRepository<ExternalLabVendorInvoiceItem, Long> {
    Optional<ExternalLabVendorInvoiceItem> findByLabTestId(Long labTestId);
    boolean existsByLabTestId(Long labTestId);
    List<ExternalLabVendorInvoiceItem> findByVendorInvoiceIdAndTenantId(Long vendorInvoiceId, Long tenantId);
}
