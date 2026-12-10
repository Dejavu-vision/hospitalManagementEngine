package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.LabCategoryDto;
import com.curamatrix.hsm.entity.LabCategory;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.LabCategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class LabCategoryService {

    private final LabCategoryRepository categoryRepository;
    private final LabAuditService auditService;

    @Transactional(readOnly = true)
    public List<LabCategoryDto> listGlobalCategories(boolean activeOnly) {
        List<LabCategory> cats = activeOnly ? categoryRepository.findGlobalActive() : categoryRepository.findAllGlobal();
        return cats.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<LabCategoryDto> listVisibleCategoriesForTenant(Long tenantId, boolean activeOnly) {
        List<LabCategory> cats = activeOnly
                ? categoryRepository.findVisibleActiveForTenant(tenantId)
                : categoryRepository.findVisibleAllForTenant(tenantId);
        return cats.stream().map(this::toDto).toList();
    }

    @Transactional
    public LabCategoryDto saveCategory(Long tenantId, Long id, LabCategoryDto request) {
        String normalizedCode = request.getCode().trim().toUpperCase().replace(" ", "_");
        LabCategory entity;
        boolean isCreate = (id == null);

        if (isCreate) {
            boolean duplicate = (tenantId == null)
                    ? categoryRepository.findByCodeAndTenantIdIsNull(normalizedCode).isPresent()
                    : categoryRepository.findByCodeAndTenantId(normalizedCode, tenantId).isPresent();
            if (duplicate) {
                throw new DuplicateResourceException("LabCategory", "code", normalizedCode);
            }
            User actor = auditService.resolveCurrentUser();
            entity = LabCategory.builder()
                    .tenantId(tenantId)
                    .code(normalizedCode)
                    .createdByUserId(actor != null ? actor.getId() : null)
                    .build();
        } else {
            entity = (tenantId == null)
                    ? categoryRepository.findByIdAndTenantIdIsNull(id)
                        .orElseThrow(() -> new ResourceNotFoundException("LabCategory", "id", id))
                    : categoryRepository.findByIdAndTenantId(id, tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("LabCategory", "id", id));
            if (!entity.getCode().equals(normalizedCode)) {
                boolean duplicate = (tenantId == null)
                        ? categoryRepository.findByCodeAndTenantIdIsNull(normalizedCode).isPresent()
                        : categoryRepository.findByCodeAndTenantId(normalizedCode, tenantId).isPresent();
                if (duplicate) {
                    throw new DuplicateResourceException("LabCategory", "code", normalizedCode);
                }
                entity.setCode(normalizedCode);
            }
        }

        entity.setName(request.getName().trim());
        entity.setDescription(request.getDescription());
        entity.setDisplayOrder(request.getDisplayOrder() != null ? request.getDisplayOrder() : 0);
        if (request.getActive() != null) {
            entity.setActive(request.getActive());
        }
        if (request.getParentCategoryId() != null && !request.getParentCategoryId().equals(entity.getId())) {
            LabCategory parent = categoryRepository.findById(request.getParentCategoryId())
                    .orElseThrow(() -> new ResourceNotFoundException("LabCategory", "parentCategoryId", request.getParentCategoryId()));
            entity.setParentCategory(parent);
        } else if (request.getParentCategoryId() == null) {
            entity.setParentCategory(null);
        }

        LabCategory saved = categoryRepository.save(entity);
        auditService.record(tenantId, "LabCategory", saved.getId(), isCreate ? "CREATE" : "UPDATE",
                (isCreate ? "Created" : "Updated") + " lab category " + saved.getCode() + " (" + saved.getName() + ")",
                null, saved.getCode());
        return toDto(saved);
    }

    public LabCategory resolveVisibleCategory(Long categoryId, Long tenantId) {
        if (categoryId == null) return null;
        LabCategory cat = categoryRepository.findById(categoryId)
                .orElseThrow(() -> new ResourceNotFoundException("LabCategory", "id", categoryId));
        if (cat.getTenantId() != null && !cat.getTenantId().equals(tenantId)) {
            throw new ResourceNotFoundException("LabCategory", "id", categoryId);
        }
        return cat;
    }

    public LabCategoryDto toDto(LabCategory c) {
        if (c == null) return null;
        return LabCategoryDto.builder()
                .id(c.getId())
                .tenantId(c.getTenantId())
                .isGlobal(c.getTenantId() == null)
                .code(c.getCode())
                .name(c.getName())
                .parentCategoryId(c.getParentCategory() != null ? c.getParentCategory().getId() : null)
                .parentCategoryName(c.getParentCategory() != null ? c.getParentCategory().getName() : null)
                .description(c.getDescription())
                .displayOrder(c.getDisplayOrder())
                .active(c.isActive())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .build();
    }
}
