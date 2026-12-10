package com.curamatrix.hsm.service;

import com.curamatrix.hsm.config.CacheConfig;
import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
import com.curamatrix.hsm.enums.ServiceCategory;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HospitalInvestigationService {

    private final HospitalInvestigationRepository hospInvRepository;
    private final InvestigationMasterRepository masterRepository;
    private final HospitalLabDepartmentRepository labDeptRepository;
    private final InvestigationPriceRepository priceRepository;
    private final InvestigationTemplateRepository templateRepository;
    private final LabServiceRepository labServiceRepository;
    private final LabTestRepository labTestRepository;
    private final LabCategoryService categoryService;
    private final InvestigationTemplateService templateService;
    private final InvestigationPanelService panelService;
    private final LabAuditService auditService;

    @Transactional(readOnly = true)
    public Page<InvestigationMasterDto> discoverCentralCatalogue(String q, Long categoryId, InvestigationType type, Pageable pageable) {
        Long tenantId = TenantContext.getTenantId();
        String cleanQ = (q != null && !q.trim().isEmpty()) ? q.trim() : null;
        Page<InvestigationMaster> page = masterRepository.searchMasters(cleanQ, categoryId, type, MasterInvestigationStatus.PUBLISHED, pageable);
        Set<Long> adoptedIds = new HashSet<>(hospInvRepository.findAdoptedMasterIdsByTenantId(tenantId));
        List<Long> ids = page.getContent().stream().map(InvestigationMaster::getId).toList();
        Map<Long, InvestigationTemplate> tplMap = ids.isEmpty()
                ? Collections.emptyMap()
                : templateRepository.findByMasterInvestigationIdInAndActiveTrue(ids).stream()
                        .collect(Collectors.toMap(t -> t.getMasterInvestigation().getId(), t -> t, (a, b) -> a));

        return page.map(m -> {
            InvestigationTemplate tpl = tplMap.get(m.getId());
            return InvestigationMasterDto.builder()
                    .id(m.getId())
                    .code(m.getCode())
                    .name(m.getName())
                    .categoryId(m.getCategory() != null ? m.getCategory().getId() : null)
                    .categoryName(m.getCategory() != null ? m.getCategory().getName() : null)
                    .categoryCode(m.getCategory() != null ? m.getCategory().getCode() : null)
                    .subcategory(m.getSubcategory())
                    .description(m.getDescription())
                    .investigationType(m.getInvestigationType())
                    .sampleType(m.getSampleType())
                    .tubeName(m.getTubeName())
                    .tubeColor(m.getTubeColor())
                    .collectionInstructions(m.getCollectionInstructions())
                    .processingMethodology(m.getProcessingMethodology())
                    .defaultTurnaroundTime(m.getDefaultTurnaroundTime())
                    .fastingRequired(m.isFastingRequired())
                    .status(m.getStatus())
                    .hasTemplate(tpl != null && tpl.getActivePublishedVersionId() != null)
                    .activeTemplateId(tpl != null ? tpl.getId() : null)
                    .activeTemplateVersion(tpl != null ? tpl.getActiveVersionNumber() : null)
                    .adoptedByCurrentHospital(adoptedIds.contains(m.getId()))
                    .build();
        });
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_LAB_SERVICES, allEntries = true)
    public HospitalInvestigationDto adoptFromMaster(Long masterId, AdoptMasterRequest req) {
        Long tenantId = TenantContext.getTenantId();
        InvestigationMaster master = masterRepository.findByIdWithCategory(masterId)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", masterId));
        if (master.getStatus() == MasterInvestigationStatus.ARCHIVED) {
            throw new InvalidStateTransitionException("Archived central investigations cannot be newly enabled.");
        }

        Optional<HospitalInvestigation> existingOpt = hospInvRepository.findByMasterInvestigationIdAndTenantId(masterId, tenantId);
        if (existingOpt.isPresent()) {
            HospitalInvestigation existing = existingOpt.get();
            existing.setEnabled(true);
            existing.setActive(true);
            hospInvRepository.save(existing);
            syncLinkedLabService(existing, req != null ? req.getStandardPrice() : null);
            return getById(existing.getId());
        }

        String localCode = (req != null && req.getLocalCode() != null && !req.getLocalCode().isBlank())
                ? req.getLocalCode().trim().toUpperCase().replace(" ", "_")
                : master.getCode();
        if (hospInvRepository.findByLocalCodeAndTenantId(localCode, tenantId).isPresent()) {
            throw new DuplicateResourceException("HospitalInvestigation", "localCode", localCode);
        }

        HospitalLabDepartment dept = (req != null && req.getLabDepartmentId() != null)
                ? labDeptRepository.findByIdAndTenantId(req.getLabDepartmentId(), tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("HospitalLabDepartment", "id", req.getLabDepartmentId()))
                : null;

        User actor = auditService.resolveCurrentUser();
        HospitalInvestigation hi = HospitalInvestigation.builder()
                .masterInvestigation(master)
                .labDepartment(dept)
                .localCode(localCode)
                .name(req != null && req.getCustomName() != null && !req.getCustomName().isBlank()
                        ? req.getCustomName().trim() : master.getName())
                .category(master.getCategory())
                .subcategory(master.getSubcategory())
                .description(master.getDescription())
                .investigationType(master.getInvestigationType())
                .sampleType(master.getSampleType())
                .tubeName(master.getTubeName())
                .tubeColor(master.getTubeColor())
                .specimenRequirements(master.getSpecimenRequirements())
                .collectionInstructions(master.getCollectionInstructions())
                .processingMethodology(master.getProcessingMethodology())
                .turnaroundTime(master.getDefaultTurnaroundTime())
                .fastingRequired(master.isFastingRequired())
                .isCustom(false)
                .enabled(true)
                .active(true)
                .adoptedMasterVersion(master.getVersion())
                .createdByUserId(actor != null ? actor.getId() : null)
                .updatedByUserId(actor != null ? actor.getId() : null)
                .build();
        hi.setTenantId(tenantId);
        hi = hospInvRepository.save(hi);

        BigDecimal stdPrice = (req != null && req.getStandardPrice() != null) ? req.getStandardPrice() : new BigDecimal("350.00");
        upsertPriceRow(hi, "STANDARD", stdPrice, tenantId);
        syncLinkedLabService(hi, stdPrice);

        boolean copyTpl = req == null || req.isCopyTemplate();
        boolean copyRanges = req == null || req.isCopyReferenceRanges();
        if (copyTpl) {
            templateService.cloneMasterTemplateToHospital(master, hi, tenantId, copyRanges);
        }

        auditService.record(tenantId, "HospitalInvestigation", hi.getId(), "ADOPT_MASTER",
                "Adopted central investigation " + master.getCode() + " as " + hi.getLocalCode(), null, hi.getLocalCode());
        return getById(hi.getId());
    }

    @Transactional(readOnly = true)
    public Page<HospitalInvestigationDto> listHospitalInvestigations(String q, Long categoryId, InvestigationType type, boolean enabledOnly, Pageable pageable) {
        Long tenantId = TenantContext.getTenantId();
        String cleanQ = (q != null && !q.trim().isEmpty()) ? q.trim() : null;
        Page<HospitalInvestigation> page = hospInvRepository.searchHospitalInvestigations(tenantId, cleanQ, categoryId, type, enabledOnly, pageable);
        List<Long> ids = page.getContent().stream().map(HospitalInvestigation::getId).toList();
        if (ids.isEmpty()) return page.map(hi -> toDto(hi, List.of(), null));

        Map<Long, List<InvestigationPrice>> pricesByInv = priceRepository
                .findByHospitalInvestigationIdInAndTenantIdAndActiveTrue(ids, tenantId).stream()
                .collect(Collectors.groupingBy(p -> p.getHospitalInvestigation().getId()));

        Map<Long, InvestigationTemplate> tplByInv = templateRepository
                .findByHospitalInvestigationIdInAndTenantIdAndActiveTrue(ids, tenantId).stream()
                .collect(Collectors.toMap(t -> t.getHospitalInvestigation().getId(), t -> t, (a, b) -> a));

        return page.map(hi -> toDto(hi, pricesByInv.getOrDefault(hi.getId(), List.of()), tplByInv.get(hi.getId())));
    }

    @Transactional(readOnly = true)
    public HospitalInvestigationDto getById(Long id) {
        Long tenantId = TenantContext.getTenantId();
        HospitalInvestigation hi = hospInvRepository.findDetailedByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", id));
        List<InvestigationPrice> prices = priceRepository.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(id, tenantId);
        InvestigationTemplate tpl = templateRepository.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(id, tenantId).orElse(null);
        HospitalInvestigationDto dto = toDto(hi, prices, tpl);
        InvestigationPanelDto panel = panelService.getHospitalPanel(id, tenantId);
        if (panel != null) dto.setPanelItems(panel.getItems());
        return dto;
    }

    @Transactional(readOnly = true)
    public HospitalInvestigationDto getByLabServiceId(Long labServiceId) {
        Long tenantId = TenantContext.getTenantId();
        return hospInvRepository.findByLabServiceIdAndTenantId(labServiceId, tenantId)
                .map(hi -> getById(hi.getId()))
                .orElse(null);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_LAB_SERVICES, allEntries = true)
    public HospitalInvestigationDto saveHospitalInvestigation(Long id, HospitalInvestigationDto req) {
        Long tenantId = TenantContext.getTenantId();
        String localCode = req.getLocalCode().trim().toUpperCase().replace(" ", "_");
        boolean isCreate = (id == null);
        HospitalInvestigation hi;

        if (isCreate) {
            if (hospInvRepository.findByLocalCodeAndTenantId(localCode, tenantId).isPresent()) {
                throw new DuplicateResourceException("HospitalInvestigation", "localCode", localCode);
            }
            User actor = auditService.resolveCurrentUser();
            hi = HospitalInvestigation.builder()
                    .localCode(localCode)
                    .isCustom(true)
                    .enabled(true)
                    .active(true)
                    .createdByUserId(actor != null ? actor.getId() : null)
                    .build();
            hi.setTenantId(tenantId);
        } else {
            hi = hospInvRepository.findByIdAndTenantId(id, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", id));
            if (!hi.getLocalCode().equals(localCode) && hospInvRepository.findByLocalCodeAndTenantId(localCode, tenantId).isPresent()) {
                throw new DuplicateResourceException("HospitalInvestigation", "localCode", localCode);
            }
            hi.setLocalCode(localCode);
        }

        User actor = auditService.resolveCurrentUser();
        hi.setUpdatedByUserId(actor != null ? actor.getId() : null);
        hi.setName(req.getName().trim());
        hi.setCategory(req.getCategoryId() != null ? categoryService.resolveVisibleCategory(req.getCategoryId(), tenantId) : null);
        hi.setSubcategory(req.getSubcategory());
        hi.setDescription(req.getDescription());
        hi.setInvestigationType(req.getInvestigationType() != null ? req.getInvestigationType() : InvestigationType.SINGLE);
        hi.setSampleType(req.getSampleType());
        hi.setTubeName(req.getTubeName());
        hi.setTubeColor(req.getTubeColor());
        hi.setSpecimenRequirements(req.getSpecimenRequirements());
        hi.setCollectionInstructions(req.getCollectionInstructions());
        hi.setProcessingMethodology(req.getProcessingMethodology());
        hi.setTurnaroundTime(req.getTurnaroundTime());
        hi.setFastingRequired(req.isFastingRequired());
        hi.setReportingPreferencesJson(req.getReportingPreferencesJson());
        if (req.getLabDepartmentId() != null) {
            hi.setLabDepartment(labDeptRepository.findByIdAndTenantId(req.getLabDepartmentId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("HospitalLabDepartment", "id", req.getLabDepartmentId())));
        } else {
            hi.setLabDepartment(null);
        }

        hi = hospInvRepository.save(hi);

        BigDecimal stdPrice = req.getStandardPrice();
        if (stdPrice != null) {
            upsertPriceRow(hi, "STANDARD", stdPrice, tenantId);
        }
        if (req.getPrices() != null) {
            for (InvestigationPriceDto p : req.getPrices()) {
                if (p.getAmount() != null && p.getPriceType() != null) {
                    upsertPriceRow(hi, p.getPriceType().trim().toUpperCase(), p.getAmount(), tenantId);
                }
            }
        }
        syncLinkedLabService(hi, stdPrice);

        auditService.record(tenantId, "HospitalInvestigation", hi.getId(), isCreate ? "CREATE" : "UPDATE",
                (isCreate ? "Created" : "Updated") + " hospital investigation " + hi.getLocalCode() + " - " + hi.getName(),
                null, hi.getLocalCode());
        return getById(hi.getId());
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_LAB_SERVICES, allEntries = true)
    public HospitalInvestigationDto duplicateHospitalInvestigation(Long id) {
        Long tenantId = TenantContext.getTenantId();
        HospitalInvestigation src = hospInvRepository.findDetailedByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", id));
        String newCode = generateCopyCode(src.getLocalCode(), tenantId);
        User actor = auditService.resolveCurrentUser();

        HospitalInvestigation copy = HospitalInvestigation.builder()
                .labDepartment(src.getLabDepartment())
                .localCode(newCode)
                .name(src.getName() + " (Copy)")
                .category(src.getCategory())
                .subcategory(src.getSubcategory())
                .description(src.getDescription())
                .investigationType(src.getInvestigationType())
                .sampleType(src.getSampleType())
                .tubeName(src.getTubeName())
                .tubeColor(src.getTubeColor())
                .specimenRequirements(src.getSpecimenRequirements())
                .collectionInstructions(src.getCollectionInstructions())
                .processingMethodology(src.getProcessingMethodology())
                .turnaroundTime(src.getTurnaroundTime())
                .fastingRequired(src.isFastingRequired())
                .reportingPreferencesJson(src.getReportingPreferencesJson())
                .isCustom(true)
                .enabled(true)
                .active(true)
                .createdByUserId(actor != null ? actor.getId() : null)
                .updatedByUserId(actor != null ? actor.getId() : null)
                .build();
        copy.setTenantId(tenantId);
        copy = hospInvRepository.save(copy);

        List<InvestigationPrice> srcPrices = priceRepository.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(src.getId(), tenantId);
        BigDecimal stdPrice = null;
        for (InvestigationPrice sp : srcPrices) {
            upsertPriceRow(copy, sp.getPriceType(), sp.getAmount(), tenantId);
            if ("STANDARD".equalsIgnoreCase(sp.getPriceType())) stdPrice = sp.getAmount();
        }
        syncLinkedLabService(copy, stdPrice != null ? stdPrice : new BigDecimal("350.00"));

        InvestigationTemplateDto tpl = templateService.getTemplateForHospital(src.getId(), tenantId);
        if (tpl != null && tpl.getActiveVersion() != null) {
            TemplateVersionDto cloneVer = tpl.getActiveVersion();
            cloneVer.setId(null);
            cloneVer.setTemplateName(copy.getName() + " Template");
            cloneVer.setChangeDescription("Duplicated from " + src.getLocalCode());
            templateService.saveDraftForOwner(tenantId, null, copy, cloneVer);
        }

        auditService.record(tenantId, "HospitalInvestigation", copy.getId(), "DUPLICATE",
                "Duplicated " + src.getLocalCode() + " into " + copy.getLocalCode(), src.getLocalCode(), copy.getLocalCode());
        return getById(copy.getId());
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_LAB_SERVICES, allEntries = true)
    public HospitalInvestigationDto toggleEnabled(Long id, boolean enabled) {
        Long tenantId = TenantContext.getTenantId();
        HospitalInvestigation hi = hospInvRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", id));
        hi.setEnabled(enabled);
        hospInvRepository.save(hi);
        syncLinkedLabService(hi, null);
        auditService.record(tenantId, "HospitalInvestigation", id, enabled ? "ENABLE" : "DISABLE",
                (enabled ? "Enabled " : "Disabled ") + hi.getLocalCode(), null, null);
        return getById(id);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_LAB_SERVICES, allEntries = true)
    public void deleteHospitalInvestigation(Long id) {
        Long tenantId = TenantContext.getTenantId();
        HospitalInvestigation hi = hospInvRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", id));
        boolean used = labTestRepository.existsByHospitalInvestigationId(id)
                || (hi.getLabService() != null && labTestRepository.existsByLabServiceId(hi.getLabService().getId()));
        if (used) {
            throw new InvalidStateTransitionException("Cannot delete investigation linked to patient test records. Disable it instead.");
        }
        hi.setActive(false);
        hi.setEnabled(false);
        hospInvRepository.save(hi);
        syncLinkedLabService(hi, null);
        auditService.record(tenantId, "HospitalInvestigation", id, "ARCHIVE",
                "Archived hospital investigation " + hi.getLocalCode(), hi.getLocalCode(), null);
    }

    private void upsertPriceRow(HospitalInvestigation hi, String priceType, BigDecimal amount, Long tenantId) {
        if (amount == null) return;
        InvestigationPrice price = priceRepository
                .findFirstByHospitalInvestigationIdAndTenantIdAndPriceTypeAndActiveTrue(hi.getId(), tenantId, priceType)
                .orElseGet(() -> {
                    InvestigationPrice np = InvestigationPrice.builder()
                            .hospitalInvestigation(hi)
                            .priceType(priceType)
                            .effectiveFrom(LocalDate.now())
                            .active(true)
                            .build();
                    np.setTenantId(tenantId);
                    return np;
                });
        price.setAmount(amount);
        priceRepository.save(price);
    }

    private void syncLinkedLabService(HospitalInvestigation hi, BigDecimal explicitPrice) {
        Long tenantId = hi.getTenantId();
        BigDecimal priceVal = explicitPrice;
        if (priceVal == null) {
            priceVal = priceRepository
                    .findFirstByHospitalInvestigationIdAndTenantIdAndPriceTypeAndActiveTrue(hi.getId(), tenantId, "STANDARD")
                    .map(InvestigationPrice::getAmount)
                    .orElse(new BigDecimal("350.00"));
        }

        ServiceCategory mappedCat = hi.getCategory() != null
                ? ServiceCategory.fromString(hi.getCategory().getCode())
                : ServiceCategory.OTHER;

        LabService svc = hi.getLabService();
        if (svc == null) {
            svc = labServiceRepository.findByServiceCodeAndTenantId(hi.getLocalCode(), tenantId).orElse(null);
        }
        if (svc == null) {
            svc = LabService.builder()
                    .serviceCode(hi.getLocalCode())
                    .serviceName(hi.getName())
                    .category(mappedCat)
                    .description(hi.getDescription())
                    .defaultPrice(priceVal)
                    .active(hi.isEnabled() && hi.isActive())
                    .build();
            svc.setTenantId(tenantId);
        } else {
            svc.setServiceCode(hi.getLocalCode());
            svc.setServiceName(hi.getName());
            svc.setCategory(mappedCat);
            if (hi.getDescription() != null) svc.setDescription(hi.getDescription());
            if (explicitPrice != null) svc.setDefaultPrice(priceVal);
            svc.setActive(hi.isEnabled() && hi.isActive());
        }
        svc = labServiceRepository.save(svc);
        if (hi.getLabService() == null || !hi.getLabService().getId().equals(svc.getId())) {
            hi.setLabService(svc);
            hospInvRepository.save(hi);
        }
    }

    private String generateCopyCode(String baseCode, Long tenantId) {
        for (int i = 1; i <= 50; i++) {
            String candidate = baseCode + "_COPY" + (i > 1 ? i : "");
            if (hospInvRepository.findByLocalCodeAndTenantId(candidate, tenantId).isEmpty()) return candidate;
        }
        return baseCode + "_" + System.currentTimeMillis() % 10000;
    }

    private HospitalInvestigationDto toDto(HospitalInvestigation hi, List<InvestigationPrice> prices, InvestigationTemplate tpl) {
        BigDecimal stdPrice = prices.stream()
                .filter(p -> "STANDARD".equalsIgnoreCase(p.getPriceType()))
                .map(InvestigationPrice::getAmount)
                .findFirst()
                .orElse(hi.getLabService() != null ? hi.getLabService().getDefaultPrice() : BigDecimal.ZERO);

        return HospitalInvestigationDto.builder()
                .id(hi.getId())
                .masterInvestigationId(hi.getMasterInvestigation() != null ? hi.getMasterInvestigation().getId() : null)
                .masterCode(hi.getMasterInvestigation() != null ? hi.getMasterInvestigation().getCode() : null)
                .masterName(hi.getMasterInvestigation() != null ? hi.getMasterInvestigation().getName() : null)
                .labDepartmentId(hi.getLabDepartment() != null ? hi.getLabDepartment().getId() : null)
                .labDepartmentName(hi.getLabDepartment() != null ? hi.getLabDepartment().getName() : null)
                .labServiceId(hi.getLabService() != null ? hi.getLabService().getId() : null)
                .localCode(hi.getLocalCode())
                .name(hi.getName())
                .categoryId(hi.getCategory() != null ? hi.getCategory().getId() : null)
                .categoryName(hi.getCategory() != null ? hi.getCategory().getName() : null)
                .categoryCode(hi.getCategory() != null ? hi.getCategory().getCode() : null)
                .subcategory(hi.getSubcategory())
                .description(hi.getDescription())
                .investigationType(hi.getInvestigationType())
                .sampleType(hi.getSampleType())
                .tubeName(hi.getTubeName())
                .tubeColor(hi.getTubeColor())
                .specimenRequirements(hi.getSpecimenRequirements())
                .collectionInstructions(hi.getCollectionInstructions())
                .processingMethodology(hi.getProcessingMethodology())
                .turnaroundTime(hi.getTurnaroundTime())
                .fastingRequired(hi.isFastingRequired())
                .reportingPreferencesJson(hi.getReportingPreferencesJson())
                .custom(hi.isCustom())
                .enabled(hi.isEnabled())
                .active(hi.isActive())
                .adoptedMasterVersion(hi.getAdoptedMasterVersion())
                .standardPrice(stdPrice)
                .prices(prices.stream().map(p -> InvestigationPriceDto.builder()
                        .id(p.getId())
                        .priceType(p.getPriceType())
                        .amount(p.getAmount())
                        .effectiveFrom(p.getEffectiveFrom())
                        .active(p.isActive())
                        .build()).toList())
                .hasTemplate(tpl != null && tpl.getActivePublishedVersionId() != null)
                .activeTemplateId(tpl != null ? tpl.getId() : null)
                .activeTemplateVersion(tpl != null ? tpl.getActiveVersionNumber() : null)
                .activePublishedVersionId(tpl != null ? tpl.getActivePublishedVersionId() : null)
                .updatedAt(hi.getUpdatedAt())
                .build();
    }
}
