package com.curamatrix.hsm.service;

import com.curamatrix.hsm.config.CacheConfig;
import com.curamatrix.hsm.entity.HospitalService;
import com.curamatrix.hsm.enums.BedType;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.HospitalServiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class CatalogResolverService {

    private final HospitalServiceRepository hospitalServiceRepository;

    /**
     * Resolves REGISTRATION fee for a specific department.
     * Priority: department-specific REGISTRATION service → global "REG_FEE" code →
     * any active REGISTRATION service without a department (Hospital-wide catalog
     * entry).
     * Returns null if nothing is configured.
     */
    public HospitalService resolveRegistrationFee(Long departmentId, Long tenantId) {
        // 1st: Look for a REGISTRATION service linked to this department
        if (departmentId != null) {
            Optional<HospitalService> deptReg = hospitalServiceRepository
                    .findAllByItemTypeAndTenantIdAndActiveTrue(BillingItemType.REGISTRATION, tenantId)
                    .stream()
                    .filter(s -> s.getDepartment() != null && s.getDepartment().getId().equals(departmentId))
                    .findFirst();
            if (deptReg.isPresent()) {
                log.debug("Resolved department-specific registration fee for dept {} tenant {}", departmentId,
                        tenantId);
                return deptReg.get();
            }
        }
        // 2nd: Global resolution — legacy code first, then any Hospital-wide
        // REGISTRATION service
        HospitalService global = resolveGlobalByType(BillingItemType.REGISTRATION, "REG_FEE", tenantId);
        if (global != null) {
            log.debug("Resolved global registration fee ({} ) for tenant {}", global.getServiceCode(), tenantId);
        }
        return global;
    }

    /**
     * Resolves a global (Hospital-wide) service of the given billing type.
     * Priority: legacy well-known service code → any active service of that type
     * with no department.
     * This is what makes services added under the catalog's "Hospital-wide" section
     * usable
     * in patient registration regardless of the service code the admin chose.
     */
    private HospitalService resolveGlobalByType(BillingItemType type, String legacyServiceCode, Long tenantId) {
        Optional<HospitalService> byCode = hospitalServiceRepository
                .findByServiceCodeAndTenantIdAndActiveTrue(legacyServiceCode, tenantId);
        if (byCode.isPresent()) {
            return byCode.get();
        }
        return hospitalServiceRepository
                .findAllByItemTypeAndTenantIdAndActiveTrue(type, tenantId)
                .stream()
                .filter(s -> s.getDepartment() == null)
                .findFirst()
                .orElse(null);
    }

    /**
     * Resolves a required service by code. Returns null if not found (caller
     * decides behavior).
     */
    public HospitalService resolveRequired(String serviceCode, Long tenantId) {
        return hospitalServiceRepository.findByServiceCodeAndTenantIdAndActiveTrue(serviceCode, tenantId)
                .orElse(null);
    }

    /**
     * Resolves BED_CHARGE for a specific room type.
     * Convention: service code = "BED_CHARGE_{ROOM_TYPE}" (e.g., BED_CHARGE_ICU).
     * Falls back to any active BED_CHARGE service whose code or name contains the
     * room type,
     * and throws IllegalStateException (HTTP 400) rather than 404 so reverse
     * proxies / CloudFront
     * do not swallow the configuration error as index.html.
     */
    @Cacheable(cacheNames = CacheConfig.CACHE_HOSPITAL_SERVICES, key = "'bed_' + #p1 + '_' + #p0.name()")
    public HospitalService resolveBedCharge(BedType roomType, Long tenantId) {
        if (roomType == null) {
            throw new IllegalStateException(
                    "Room type is not configured for this bed. Please edit the room in Bed Management first.");
        }
        String typeName = roomType.name();
        String serviceCode = "BED_CHARGE_" + typeName;
        Optional<HospitalService> exact = hospitalServiceRepository
                .findByServiceCodeAndTenantIdAndActiveTrue(serviceCode, tenantId);
        if (exact.isPresent()) {
            return exact.get();
        }
        // Fallback: match active BED_CHARGE service by code/name containing the room
        // type (e.g. "GENERAL" / "ICU")
        String needle = typeName.toLowerCase().replace('_', ' ');
        Optional<HospitalService> byType = hospitalServiceRepository
                .findAllByItemTypeAndTenantIdAndActiveTrue(BillingItemType.BED_CHARGE, tenantId)
                .stream()
                .filter(s -> {
                    String c = (s.getServiceCode() != null ? s.getServiceCode() : "").toLowerCase().replace('_', ' ');
                    String n = (s.getServiceName() != null ? s.getServiceName() : "").toLowerCase().replace('_', ' ');
                    return c.contains(needle) || n.contains(needle);
                })
                .findFirst();
        if (byType.isPresent()) {
            return byType.get();
        }
        log.error("Bed charge service '{}' not configured for tenant {}", serviceCode, tenantId);
        throw new IllegalStateException(
                "Bed charge service (" + serviceCode + ") is not configured for this hospital. " +
                        "Please add a BED_CHARGE service for room type '" + typeName + "' in the Service Catalog.");
    }

    /**
     * Resolves CONSULTATION fee: department-specific catalog rate first, then the
     * legacy "CONSULT" code, then any active Hospital-wide (department-less)
     * CONSULTATION service. Non-throwing: returns Optional.empty() if not
     * configured.
     */
    public Optional<HospitalService> resolveConsultation(Long departmentId, Long tenantId) {
        // 1st: Look for CONSULTATION service linked to the department
        if (departmentId != null) {
            Optional<HospitalService> deptService = hospitalServiceRepository
                    .findAllByItemTypeAndTenantIdAndActiveTrue(BillingItemType.CONSULTATION, tenantId)
                    .stream()
                    .filter(s -> s.getDepartment() != null && s.getDepartment().getId().equals(departmentId))
                    .findFirst();
            if (deptService.isPresent()) {
                log.debug("Resolved consultation fee from department {} for tenant {}", departmentId, tenantId);
                return deptService;
            }
        }

        // 2nd: Global resolution — legacy code first, then any Hospital-wide
        // CONSULTATION service
        HospitalService global = resolveGlobalByType(BillingItemType.CONSULTATION, "CONSULT", tenantId);
        if (global != null) {
            log.debug("Resolved global consultation fee ({}) for tenant {}", global.getServiceCode(), tenantId);
            return Optional.of(global);
        }

        log.debug("No consultation fee configured for department {} or globally for tenant {} - defaulting to empty",
                departmentId, tenantId);
        return Optional.empty();
    }

    /**
     * Resolves an optional service. Returns Optional.empty() if not configured.
     */
    public Optional<HospitalService> resolveOptional(String serviceCode, Long tenantId) {
        Optional<HospitalService> service = hospitalServiceRepository
                .findByServiceCodeAndTenantIdAndActiveTrue(serviceCode, tenantId);
        if (service.isEmpty()) {
            log.info("Optional service '{}' not configured for tenant {} — skipping", serviceCode, tenantId);
        }
        return service;
    }
}
