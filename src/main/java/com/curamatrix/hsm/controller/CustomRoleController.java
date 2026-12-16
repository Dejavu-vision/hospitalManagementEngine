package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.request.CustomRoleRequest;
import com.curamatrix.hsm.entity.CustomRole;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.CustomRoleRepository;
import com.curamatrix.hsm.security.SecurityAccessHelper;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/admin/custom-roles")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
public class CustomRoleController {

    private final CustomRoleRepository customRoleRepository;
    private final SecurityAccessHelper accessGuard;

    @GetMapping
    public ResponseEntity<List<CustomRole>> listCustomRoles() {
        Long tenantId = accessGuard.requireTenantId();
        return ResponseEntity.ok(customRoleRepository.findByTenantIdOrderByNameAsc(tenantId));
    }

    @PostMapping
    @Transactional
    public ResponseEntity<CustomRole> createCustomRole(@Valid @RequestBody CustomRoleRequest request) {
        Long tenantId = accessGuard.requireTenantId();
        accessGuard.assertCanManageRole(request.getBaseRole());

        String trimmedName = request.getName().trim();
        String code = toRoleCode(trimmedName);

        customRoleRepository.findByCodeAndTenantId(code, tenantId).ifPresent(existing -> {
            throw new DuplicateResourceException("CustomRole", "name", trimmedName);
        });

        Set<String> sanitizedPages = sanitizePageKeys(request.getPageKeys());

        CustomRole role = CustomRole.builder()
                .name(trimmedName)
                .code(code)
                .baseRole(request.getBaseRole())
                .description(request.getDescription() != null ? request.getDescription().trim() : null)
                .pageKeys(sanitizedPages)
                .active(request.getActive() != null ? request.getActive() : true)
                .build();
        role.setTenantId(tenantId);

        return ResponseEntity.status(HttpStatus.CREATED).body(customRoleRepository.save(role));
    }

    @PutMapping("/{id}")
    @Transactional
    public ResponseEntity<CustomRole> updateCustomRole(
            @PathVariable Long id,
            @Valid @RequestBody CustomRoleRequest request) {
        Long tenantId = accessGuard.requireTenantId();
        accessGuard.assertCanManageRole(request.getBaseRole());

        CustomRole role = customRoleRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("CustomRole", "id", id));

        String trimmedName = request.getName().trim();
        String newCode = toRoleCode(trimmedName);
        if (!role.getCode().equals(newCode)) {
            customRoleRepository.findByCodeAndTenantId(newCode, tenantId).ifPresent(conflict -> {
                if (!conflict.getId().equals(id)) {
                    throw new DuplicateResourceException("CustomRole", "name", trimmedName);
                }
            });
        }

        role.setName(trimmedName);
        role.setCode(newCode);
        role.setBaseRole(request.getBaseRole());
        role.setDescription(request.getDescription() != null ? request.getDescription().trim() : null);
        role.setPageKeys(sanitizePageKeys(request.getPageKeys()));
        if (request.getActive() != null) {
            role.setActive(request.getActive());
        }

        return ResponseEntity.ok(customRoleRepository.save(role));
    }

    @DeleteMapping("/{id}")
    @Transactional
    public ResponseEntity<Void> deleteCustomRole(@PathVariable Long id) {
        Long tenantId = accessGuard.requireTenantId();
        CustomRole role = customRoleRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("CustomRole", "id", id));
        customRoleRepository.delete(role);
        return ResponseEntity.noContent().build();
    }

    private static String toRoleCode(String name) {
        String slug = name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
        return slug.isEmpty() ? "CUSTOM_ROLE" : slug;
    }

    private static Set<String> sanitizePageKeys(Set<String> raw) {
        if (raw == null || raw.isEmpty()) return new HashSet<>();
        return raw.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(k -> k.trim().toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(HashSet::new));
    }
}
