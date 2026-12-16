package com.curamatrix.hsm.service;

import com.curamatrix.hsm.config.CacheConfig;
import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.HospitalServiceRequest;
import com.curamatrix.hsm.dto.response.HospitalServiceResponse;
import com.curamatrix.hsm.entity.Department;
import com.curamatrix.hsm.entity.HospitalService;
import com.curamatrix.hsm.entity.HospitalServicePriceHistory;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.DepartmentRepository;
import com.curamatrix.hsm.repository.HospitalServicePriceHistoryRepository;
import com.curamatrix.hsm.repository.HospitalServiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class HospitalServiceCatalogService {

    private final HospitalServiceRepository hospitalServiceRepository;
    private final DepartmentRepository departmentRepository;
    private final HospitalServicePriceHistoryRepository priceHistoryRepository;

    private void recordPriceChange(HospitalService service, BigDecimal previousPrice, BigDecimal newPrice, Long tenantId) {
        if (newPrice == null) return;
        if (previousPrice != null && previousPrice.compareTo(newPrice) == 0) return;
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actor = (auth != null && auth.getName() != null) ? auth.getName() : "System";
        HospitalServicePriceHistory entry = HospitalServicePriceHistory.builder()
                .hospitalServiceId(service.getId())
                .serviceCode(service.getServiceCode())
                .serviceName(service.getServiceName())
                .previousPrice(previousPrice)
                .newPrice(newPrice)
                .changedBy(actor)
                .changedAt(LocalDateTime.now())
                .build();
        entry.setTenantId(tenantId);
        priceHistoryRepository.save(entry);
    }

    @Transactional(readOnly = true)
    public List<HospitalServicePriceHistory> getPriceHistory(Long serviceId) {
        Long tenantId = TenantContext.getTenantId();
        if (serviceId != null) {
            hospitalServiceRepository.findByIdAndTenantId(serviceId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("HospitalService", "id", serviceId));
            return priceHistoryRepository.findByHospitalServiceIdAndTenantIdOrderByChangedAtDesc(serviceId, tenantId);
        }
        return priceHistoryRepository.findTop50ByTenantIdOrderByChangedAtDesc(tenantId);
    }

    @Transactional(readOnly = true)
    public List<HospitalServiceResponse> getAllServices(Long departmentId, BillingItemType type, Boolean active) {
        Long tenantId = TenantContext.getTenantId();
        
        List<HospitalService> services;
        if (departmentId != null) {
            services = hospitalServiceRepository.findAllByTenantIdAndDepartmentId(tenantId, departmentId);
        } else {
            services = hospitalServiceRepository.findAllByTenantId(tenantId);
        }

        return services.stream()
                .filter(s -> type == null || s.getItemType() == type)
                .filter(s -> active == null || s.isActive() == active)
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public HospitalServiceResponse getServiceById(Long id) {
        Long tenantId = TenantContext.getTenantId();
        HospitalService service = hospitalServiceRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalService", "id", id));
        return mapToResponse(service);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_HOSPITAL_SERVICES, allEntries = true)
    public HospitalServiceResponse createService(HospitalServiceRequest request) {
        Long tenantId = TenantContext.getTenantId();

        // Check for duplicate service code
        hospitalServiceRepository.findByServiceCodeAndTenantId(request.getServiceCode(), tenantId)
                .ifPresent(s -> {
                    throw new DuplicateResourceException("HospitalService", "serviceCode", request.getServiceCode());
                });

        HospitalService service = HospitalService.builder()
                .serviceName(request.getServiceName())
                .serviceCode(request.getServiceCode())
                .price(request.getPrice())
                .itemType(request.getItemType())
                .active(request.isActive())
                .description(request.getDescription())
                .validityPeriodDays(request.getValidityPeriodDays())
                .isInsurancePayable(request.getIsInsurancePayable() != null ? request.getIsInsurancePayable() : true)
                .insuranceRate(request.getInsuranceRate())
                .gstPercentage(request.getGstPercentage())
                .effectiveFrom(request.getEffectiveFrom())
                .build();
        
        service.setTenantId(tenantId); // Inherited from TenantAwareEntity

        if (request.getDepartmentId() != null) {
            Department dept = departmentRepository.findByIdAndTenantId(request.getDepartmentId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Department", "id", request.getDepartmentId()));
            service.setDepartment(dept);
        }

        service = hospitalServiceRepository.save(service);
        recordPriceChange(service, null, service.getPrice(), tenantId);
        log.info("Created hospital service: {} for tenant: {}", service.getServiceCode(), tenantId);
        return mapToResponse(service);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_HOSPITAL_SERVICES, allEntries = true)
    public HospitalServiceResponse updateService(Long id, HospitalServiceRequest request) {
        Long tenantId = TenantContext.getTenantId();

        HospitalService service = hospitalServiceRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalService", "id", id));

        // Check for duplicate service code if changed
        if (!service.getServiceCode().equals(request.getServiceCode())) {
            hospitalServiceRepository.findByServiceCodeAndTenantId(request.getServiceCode(), tenantId)
                    .ifPresent(s -> {
                        throw new DuplicateResourceException("HospitalService", "serviceCode", request.getServiceCode());
                    });
        }

        BigDecimal previousPrice = service.getPrice();
        service.setServiceName(request.getServiceName());
        service.setServiceCode(request.getServiceCode());
        service.setPrice(request.getPrice());
        service.setItemType(request.getItemType());
        service.setActive(request.isActive());
        service.setDescription(request.getDescription());
        service.setValidityPeriodDays(request.getValidityPeriodDays());
        service.setIsInsurancePayable(request.getIsInsurancePayable() != null ? request.getIsInsurancePayable() : true);
        service.setInsuranceRate(request.getInsuranceRate());
        service.setGstPercentage(request.getGstPercentage());
        service.setEffectiveFrom(request.getEffectiveFrom());

        if (request.getDepartmentId() != null) {
            Department dept = departmentRepository.findByIdAndTenantId(request.getDepartmentId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Department", "id", request.getDepartmentId()));
            service.setDepartment(dept);
        } else {
            service.setDepartment(null);
        }

        service = hospitalServiceRepository.save(service);
        recordPriceChange(service, previousPrice, service.getPrice(), tenantId);
        log.info("Updated hospital service: {} for tenant: {}", service.getServiceCode(), tenantId);
        return mapToResponse(service);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_HOSPITAL_SERVICES, allEntries = true)
    public void deleteService(Long id) {
        Long tenantId = TenantContext.getTenantId();
        HospitalService service = hospitalServiceRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalService", "id", id));
        try {
            hospitalServiceRepository.delete(service);
            hospitalServiceRepository.flush();
            log.info("Permanently deleted hospital service: {} for tenant: {}", id, tenantId);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw new IllegalStateException(
                    "Cannot delete service '" + service.getServiceName() + "' because it is referenced in existing billing records. Please disable (deactivate) it instead.");
        }
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_HOSPITAL_SERVICES, allEntries = true)
    public List<HospitalServiceResponse> bulkSaveServices(List<HospitalServiceRequest> requests) {
        Long tenantId = TenantContext.getTenantId();
        List<HospitalServiceResponse> responses = new java.util.ArrayList<>();

        for (HospitalServiceRequest request : requests) {
            java.util.Optional<HospitalService> existingOpt = hospitalServiceRepository.findByServiceCodeAndTenantId(request.getServiceCode(), tenantId);

            HospitalService service;
            BigDecimal previousPrice = null;
            if (existingOpt.isPresent()) {
                service = existingOpt.get();
                previousPrice = service.getPrice();
                service.setServiceName(request.getServiceName());
                service.setPrice(request.getPrice());
                service.setItemType(request.getItemType());
                service.setActive(request.isActive());
                if (request.getDescription() != null) {
                    service.setDescription(request.getDescription());
                }
                if (request.getValidityPeriodDays() != null) {
                    service.setValidityPeriodDays(request.getValidityPeriodDays());
                }
                if (request.getIsInsurancePayable() != null) {
                    service.setIsInsurancePayable(request.getIsInsurancePayable());
                }
                if (request.getInsuranceRate() != null) {
                    service.setInsuranceRate(request.getInsuranceRate());
                }
                if (request.getGstPercentage() != null) {
                    service.setGstPercentage(request.getGstPercentage());
                }
                if (request.getEffectiveFrom() != null) {
                    service.setEffectiveFrom(request.getEffectiveFrom());
                }
            } else {
                service = HospitalService.builder()
                        .serviceName(request.getServiceName())
                        .serviceCode(request.getServiceCode())
                        .price(request.getPrice())
                        .itemType(request.getItemType())
                        .active(request.isActive())
                        .description(request.getDescription())
                        .validityPeriodDays(request.getValidityPeriodDays())
                        .isInsurancePayable(request.getIsInsurancePayable() != null ? request.getIsInsurancePayable() : true)
                        .insuranceRate(request.getInsuranceRate())
                        .gstPercentage(request.getGstPercentage() != null ? request.getGstPercentage() : java.math.BigDecimal.ZERO)
                        .effectiveFrom(request.getEffectiveFrom() != null ? request.getEffectiveFrom() : java.time.LocalDate.now())
                        .build();
                service.setTenantId(tenantId);
            }

            if (request.getDepartmentId() != null) {
                Department dept = departmentRepository.findByIdAndTenantId(request.getDepartmentId(), tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Department", "id", request.getDepartmentId()));
                service.setDepartment(dept);
            } else {
                service.setDepartment(null);
            }

            service = hospitalServiceRepository.save(service);
            recordPriceChange(service, previousPrice, service.getPrice(), tenantId);
            responses.add(mapToResponse(service));
        }

        log.info("Bulk saved {} hospital services for tenant: {}", requests.size(), tenantId);
        return responses;
    }

    private HospitalServiceResponse mapToResponse(HospitalService service) {
        return HospitalServiceResponse.builder()
                .id(service.getId())
                .serviceName(service.getServiceName())
                .serviceCode(service.getServiceCode())
                .price(service.getPrice())
                .itemType(service.getItemType())
                .active(service.isActive())
                .description(service.getDescription())
                .validityPeriodDays(service.getValidityPeriodDays())
                .isInsurancePayable(service.getIsInsurancePayable())
                .departmentId(service.getDepartment() != null ? service.getDepartment().getId() : null)
                .departmentName(service.getDepartment() != null ? service.getDepartment().getName() : null)
                .insuranceRate(service.getInsuranceRate())
                .gstPercentage(service.getGstPercentage())
                .build();
    }
}
