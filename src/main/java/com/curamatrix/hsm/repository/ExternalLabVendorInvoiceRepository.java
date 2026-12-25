package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ExternalLabVendorInvoice;
import com.curamatrix.hsm.enums.VendorInvoiceStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExternalLabVendorInvoiceRepository extends JpaRepository<ExternalLabVendorInvoice, Long> {
    List<ExternalLabVendorInvoice> findByTenantIdOrderByCreatedAtDesc(Long tenantId);
    List<ExternalLabVendorInvoice> findByTenantIdAndPartnerIdOrderByCreatedAtDesc(Long tenantId, Long partnerId);
    List<ExternalLabVendorInvoice> findByTenantIdAndStatusOrderByCreatedAtDesc(Long tenantId, VendorInvoiceStatus status);
    Optional<ExternalLabVendorInvoice> findByIdAndTenantId(Long id, Long tenantId);
    long countByTenantId(Long tenantId);
}
