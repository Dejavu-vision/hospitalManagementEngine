package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LabMasterService {

    private final InvestigationMasterRepository masterRepository;
    private final HospitalInvestigationRepository hospInvRepository;
    private final InvestigationTemplateRepository templateRepository;
    private final InvestigationParameterRepository parameterRepository;
    private final TenantRepository tenantRepository;
    private final LabCategoryService categoryService;
    private final InvestigationTemplateService templateService;
    private final InvestigationPanelService panelService;
    private final LabAuditService auditService;

    @Transactional(readOnly = true)
    public Page<InvestigationMasterDto> listMasters(String q,
                                                    Long categoryId,
                                                    InvestigationType type,
                                                    MasterInvestigationStatus status,
                                                    Pageable pageable) {
        String cleanQ = (q != null && !q.trim().isEmpty()) ? q.trim() : null;
        Page<InvestigationMaster> page = masterRepository.searchMasters(cleanQ, categoryId, type, status, pageable);
        List<Long> ids = page.getContent().stream().map(InvestigationMaster::getId).toList();
        if (ids.isEmpty()) return page.map(m -> toDto(m, 0L, null));

        Map<Long, Long> usageMap = new HashMap<>();
        for (Object[] row : hospInvRepository.countTenantsByMasterIds(ids)) {
            usageMap.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
        }
        Map<Long, InvestigationTemplate> tplMap = templateRepository
                .findByMasterInvestigationIdInAndActiveTrue(ids).stream()
                .collect(Collectors.toMap(t -> t.getMasterInvestigation().getId(), t -> t, (a, b) -> a));

        return page.map(m -> toDto(m, usageMap.getOrDefault(m.getId(), 0L), tplMap.get(m.getId())));
    }

    @Transactional(readOnly = true)
    public InvestigationMasterDto getMaster(Long id) {
        InvestigationMaster master = masterRepository.findByIdWithCategory(id)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
        long usage = hospInvRepository.countDistinctTenantsByMasterId(id);
        InvestigationTemplate tpl = templateRepository.findByMasterInvestigationIdAndActiveTrue(id).orElse(null);
        InvestigationMasterDto dto = toDto(master, usage, tpl);
        InvestigationPanelDto panel = panelService.getMasterPanel(id);
        if (panel != null) dto.setPanelItems(panel.getItems());
        return dto;
    }

    @Transactional
    public InvestigationMasterDto saveMaster(Long id, InvestigationMasterDto req) {
        String code = req.getCode().trim().toUpperCase().replace(" ", "_");
        boolean isCreate = (id == null);
        InvestigationMaster master;

        if (isCreate) {
            if (masterRepository.existsByCode(code)) {
                throw new DuplicateResourceException("InvestigationMaster", "code", code);
            }
            User actor = auditService.resolveCurrentUser();
            master = InvestigationMaster.builder()
                    .code(code)
                    .createdByUserId(actor != null ? actor.getId() : null)
                    .status(req.getStatus() != null ? req.getStatus() : MasterInvestigationStatus.DRAFT)
                    .build();
        } else {
            master = masterRepository.findById(id)
                    .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
            if (!master.getCode().equals(code) && masterRepository.existsByCode(code)) {
                throw new DuplicateResourceException("InvestigationMaster", "code", code);
            }
            master.setCode(code);
        }

        User actor = auditService.resolveCurrentUser();
        master.setUpdatedByUserId(actor != null ? actor.getId() : null);
        master.setName(req.getName().trim());
        master.setCategory(req.getCategoryId() != null ? categoryService.resolveVisibleCategory(req.getCategoryId(), null) : null);
        master.setSubcategory(req.getSubcategory());
        master.setDescription(req.getDescription());
        master.setInvestigationType(req.getInvestigationType() != null ? req.getInvestigationType() : InvestigationType.SINGLE);
        master.setSampleType(req.getSampleType());
        master.setTubeName(req.getTubeName());
        master.setTubeColor(req.getTubeColor());
        master.setSpecimenRequirements(req.getSpecimenRequirements());
        master.setCollectionInstructions(req.getCollectionInstructions());
        master.setProcessingMethodology(req.getProcessingMethodology());
        master.setDefaultTurnaroundTime(req.getDefaultTurnaroundTime());
        master.setFastingRequired(req.isFastingRequired());
        if (req.getStatus() != null) {
            master.setStatus(req.getStatus());
            if (req.getStatus() == MasterInvestigationStatus.PUBLISHED && master.getPublishedAt() == null) {
                master.setPublishedAt(LocalDateTime.now());
            }
        }

        InvestigationMaster saved = masterRepository.save(master);
        auditService.record(null, "InvestigationMaster", saved.getId(), isCreate ? "CREATE" : "UPDATE",
                (isCreate ? "Created" : "Updated") + " master investigation " + saved.getCode() + " - " + saved.getName(),
                null, saved.getCode());
        return getMaster(saved.getId());
    }

    @Transactional
    public InvestigationMasterDto publishMaster(Long id) {
        InvestigationMaster master = masterRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
        master.setStatus(MasterInvestigationStatus.PUBLISHED);
        master.setPublishedAt(LocalDateTime.now());
        masterRepository.save(master);
        auditService.record(null, "InvestigationMaster", id, "PUBLISH",
                "Published master investigation " + master.getCode(), null, null);
        return getMaster(id);
    }

    @Transactional
    public InvestigationMasterDto archiveMaster(Long id) {
        InvestigationMaster master = masterRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
        master.setStatus(MasterInvestigationStatus.ARCHIVED);
        masterRepository.save(master);
        auditService.record(null, "InvestigationMaster", id, "ARCHIVE",
                "Archived master investigation " + master.getCode(), null, null);
        return getMaster(id);
    }

    @Transactional
    public InvestigationMasterDto duplicateMaster(Long id, String newCodeOpt, String newNameOpt) {
        InvestigationMaster src = masterRepository.findByIdWithCategory(id)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
        String code = (newCodeOpt != null && !newCodeOpt.isBlank())
                ? newCodeOpt.trim().toUpperCase().replace(" ", "_")
                : generateCopyCode(src.getCode());
        if (masterRepository.existsByCode(code)) {
            throw new DuplicateResourceException("InvestigationMaster", "code", code);
        }
        String name = (newNameOpt != null && !newNameOpt.isBlank())
                ? newNameOpt.trim()
                : src.getName() + " (Copy)";
        User actor = auditService.resolveCurrentUser();

        InvestigationMaster copy = masterRepository.save(InvestigationMaster.builder()
                .code(code)
                .name(name)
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
                .defaultTurnaroundTime(src.getDefaultTurnaroundTime())
                .fastingRequired(src.isFastingRequired())
                .status(MasterInvestigationStatus.DRAFT)
                .clonedFromId(src.getId())
                .createdByUserId(actor != null ? actor.getId() : null)
                .updatedByUserId(actor != null ? actor.getId() : null)
                .build());

        InvestigationTemplateDto tpl = templateService.getTemplateForMaster(src.getId());
        if (tpl != null && tpl.getActiveVersion() != null) {
            TemplateVersionDto cloneVer = tpl.getActiveVersion();
            cloneVer.setId(null);
            cloneVer.setTemplateName(copy.getName() + " Template");
            cloneVer.setChangeDescription("Duplicated from " + src.getCode());
            templateService.saveDraftForOwner(null, copy, null, cloneVer);
        }

        auditService.record(null, "InvestigationMaster", copy.getId(), "DUPLICATE",
                "Duplicated master " + src.getCode() + " into " + copy.getCode(), src.getCode(), copy.getCode());
        return getMaster(copy.getId());
    }

    @Transactional
    public void deleteMaster(Long id) {
        InvestigationMaster master = masterRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
        long usage = hospInvRepository.countDistinctTenantsByMasterId(id);
        if (usage > 0) {
            throw new InvalidStateTransitionException(
                    "Cannot permanently delete investigation '" + master.getCode() + "' because it is adopted by "
                            + usage + " hospital(s). Archive it instead.");
        }
        templateRepository.findByMasterInvestigationIdAndActiveTrue(id).ifPresent(templateRepository::delete);
        masterRepository.delete(master);
        auditService.record(null, "InvestigationMaster", id, "DELETE",
                "Deleted unreferenced master investigation " + master.getCode(), master.getCode(), null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getHospitalUsage(Long masterId) {
        List<HospitalInvestigation> adoptions = hospInvRepository.findByMasterInvestigationId(masterId);
        if (adoptions.isEmpty()) return List.of();
        Set<Long> tenantIds = adoptions.stream().map(HospitalInvestigation::getTenantId).collect(Collectors.toSet());
        Map<Long, Tenant> tenantMap = tenantRepository.findAllById(tenantIds).stream()
                .collect(Collectors.toMap(Tenant::getId, t -> t));

        return adoptions.stream().map(a -> {
            Tenant t = tenantMap.get(a.getTenantId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("hospitalInvestigationId", a.getId());
            m.put("tenantId", a.getTenantId());
            m.put("hospitalName", t != null ? t.getHospitalName() : "Hospital #" + a.getTenantId());
            m.put("tenantKey", t != null ? t.getTenantKey() : "");
            m.put("localCode", a.getLocalCode());
            m.put("displayName", a.getName());
            m.put("enabled", a.isEnabled());
            m.put("updatedAt", a.getUpdatedAt());
            return m;
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<InvestigationParameter> listGlobalParameters() {
        return parameterRepository.findGlobalActive();
    }

    @Transactional
    public InvestigationParameter saveGlobalParameter(Long id, InvestigationParameter req) {
        String code = req.getCode().trim().toUpperCase().replace(" ", "_");
        InvestigationParameter entity;
        if (id == null) {
            if (parameterRepository.findByCodeAndTenantIdIsNull(code).isPresent()) {
                throw new DuplicateResourceException("InvestigationParameter", "code", code);
            }
            entity = InvestigationParameter.builder().tenantId(null).code(code).build();
        } else {
            entity = parameterRepository.findById(id)
                    .filter(p -> p.getTenantId() == null)
                    .orElseThrow(() -> new ResourceNotFoundException("InvestigationParameter", "id", id));
            entity.setCode(code);
        }
        entity.setName(req.getName().trim());
        entity.setDescription(req.getDescription());
        if (req.getResultType() != null) entity.setResultType(req.getResultType());
        entity.setDefaultUnit(req.getDefaultUnit());
        entity.setDecimalPrecision(req.getDecimalPrecision() != null ? req.getDecimalPrecision() : 2);
        entity.setCalculationFormula(req.getCalculationFormula());
        entity.setActive(true);
        return parameterRepository.save(entity);
    }

    private String generateCopyCode(String baseCode) {
        for (int i = 1; i <= 50; i++) {
            String candidate = baseCode + "_COPY" + (i > 1 ? i : "");
            if (!masterRepository.existsByCode(candidate)) return candidate;
        }
        return baseCode + "_" + System.currentTimeMillis() % 10000;
    }

    public InvestigationMasterDto toDto(InvestigationMaster m, long usageCount, InvestigationTemplate tpl) {
        LabCategory c = m.getCategory();
        return InvestigationMasterDto.builder()
                .id(m.getId())
                .code(m.getCode())
                .name(m.getName())
                .categoryId(c != null ? c.getId() : null)
                .categoryName(c != null ? c.getName() : null)
                .categoryCode(c != null ? c.getCode() : null)
                .subcategory(m.getSubcategory())
                .description(m.getDescription())
                .investigationType(m.getInvestigationType())
                .sampleType(m.getSampleType())
                .tubeName(m.getTubeName())
                .tubeColor(m.getTubeColor())
                .specimenRequirements(m.getSpecimenRequirements())
                .collectionInstructions(m.getCollectionInstructions())
                .processingMethodology(m.getProcessingMethodology())
                .defaultTurnaroundTime(m.getDefaultTurnaroundTime())
                .fastingRequired(m.isFastingRequired())
                .status(m.getStatus())
                .publishedAt(m.getPublishedAt())
                .clonedFromId(m.getClonedFromId())
                .hospitalUsageCount(usageCount)
                .hasTemplate(tpl != null && tpl.getActivePublishedVersionId() != null)
                .activeTemplateId(tpl != null ? tpl.getId() : null)
                .activeTemplateVersion(tpl != null ? tpl.getActiveVersionNumber() : null)
                .createdAt(m.getCreatedAt())
                .updatedAt(m.getUpdatedAt())
                .build();
    }
}
