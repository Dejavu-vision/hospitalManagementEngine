package com.curamatrix.hsm.config;

import com.curamatrix.hsm.entity.Tenant;
import com.curamatrix.hsm.repository.TenantRepository;
import com.curamatrix.hsm.service.DiagnosticServiceManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Idempotent startup seeder for the Diagnostic Master Catalogue
 * (Radiology & Imaging, Cardiac, Neuro, Pulmonary, and Other Diagnostic Procedures).
 * Seeds all categories, subcategories and services from
 * classpath:seed/diagnostic_master_catalogue.json with basePrice = 0 for every hospital tenant
 * without modifying any existing service prices or Laboratory records.
 */
@Slf4j
@Component
@Order(3)
@RequiredArgsConstructor
public class DiagnosticMasterSeeder {

    private final TenantRepository tenantRepository;
    private final DiagnosticServiceManager diagnosticServiceManager;

    @EventListener(ApplicationReadyEvent.class)
    public void seedAllTenants() {
        List<Tenant> tenants;
        try {
            tenants = tenantRepository.findAll();
        } catch (Exception e) {
            log.warn("Diagnostic master seed skipped (could not load tenants): {}", e.getMessage());
            return;
        }
        for (Tenant tenant : tenants) {
            if (tenant == null || tenant.getId() == null) continue;
            if (Boolean.TRUE.equals(tenant.getOffboarded())) continue;
            try {
                Map<String, Object> result = diagnosticServiceManager.seedStandardTaxonomyForTenant(tenant.getId());
                Object created = result.get("servicesCreated");
                if (created instanceof Number n && n.intValue() > 0) {
                    log.info("Diagnostic master catalogue seeded for tenant {} ({}): {} new service(s).",
                            tenant.getId(), tenant.getTenantKey(), n.intValue());
                }
            } catch (Exception e) {
                log.warn("Diagnostic master seed failed for tenant {}: {}", tenant.getId(), e.getMessage());
            }
        }
        log.info("Diagnostic master catalogue seed check completed.");
    }
}
