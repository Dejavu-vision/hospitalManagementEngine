package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.MedicineSearchDto;
import com.curamatrix.hsm.dto.request.MedicineRequest;
import com.curamatrix.hsm.dto.response.MedicineResponse;
import com.curamatrix.hsm.entity.Medicine;
import com.curamatrix.hsm.entity.MedicineAuditLog;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.helper.MedicineMapper;
import com.curamatrix.hsm.repository.MedicineAuditLogRepository;
import com.curamatrix.hsm.repository.MedicineRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MedicineService {

    private final MedicineRepository medicineRepository;
    private final MedicineAuditLogRepository auditLogRepository;
    private final MedicineMapper medicineMapper;

    private static final int MAX_SEARCH_RESULTS = 50;
    private static final int MAX_BULK_IMPORT = 1000;

    private Long requireTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required.");
        }
        return tenantId;
    }

    private String currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }

    private String clean(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private String normalizeForm(String form) {
        String c = clean(form);
        return c != null ? c.toUpperCase() : "TABLET";
    }

    private String cap(String v, int max) {
        if (v == null) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }

    private void writeAudit(Long tenantId, Long medicineId, String medicineName, String action, String details) {
        try {
            auditLogRepository.save(MedicineAuditLog.builder()
                    .tenantId(tenantId)
                    .medicineId(medicineId)
                    .medicineName(cap(medicineName, 250))
                    .action(action)
                    .actorEmail(cap(currentActor(), 150))
                    .details(details)
                    .build());
        } catch (Exception e) {
            log.warn("Failed to write medicine audit log ({}): {}", action, e.getMessage());
        }
    }

    // ─── Doctor / Consultation Search ────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MedicineSearchDto> searchMedicines(String query) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            return Collections.emptyList();
        }
        if (!StringUtils.hasText(query)) {
            return medicineRepository.findActiveForTenant(tenantId, PageRequest.of(0, 25))
                    .stream()
                    .map(medicineMapper::toDTO)
                    .collect(Collectors.toList());
        }
        String trimmedQuery = query.trim();
        return medicineRepository.searchActiveForTenant(
                        trimmedQuery,
                        tenantId,
                        PageRequest.of(0, MAX_SEARCH_RESULTS)
                )
                .stream()
                .map(medicineMapper::toDTO)
                .collect(Collectors.toList());
    }

    // ─── Admin / Catalogue Listing ───────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MedicineResponse> listMedicines(String search, String form, String category, Boolean active) {
        Long tenantId = requireTenantId();
        String s = clean(search);
        String f = clean(form);
        String c = clean(category);
        return medicineRepository.listForTenant(tenantId, s, f, c, active).stream()
                .map(medicineMapper::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MedicineAuditLog> getAuditLogs() {
        Long tenantId = requireTenantId();
        return auditLogRepository.findByTenantIdOrderByCreatedAtDesc(tenantId, PageRequest.of(0, 50));
    }

    // ─── Manual Create / Update / Toggle Status ──────────────────────────────

    @Transactional
    public MedicineResponse createMedicine(MedicineRequest request) {
        Long tenantId = requireTenantId();
        String name = request.getName().trim();
        String strength = clean(request.getStrength());
        String form = normalizeForm(request.getForm());

        if (medicineRepository.findDuplicate(tenantId, name, strength != null ? strength : "", form).isPresent()) {
            throw new DuplicateResourceException("Medicine", "name",
                    name + (strength != null ? " " + strength : "") + " (" + form + ")");
        }

        Medicine med = Medicine.builder()
                .name(cap(name, 200))
                .genericName(cap(clean(request.getGenericName()), 200))
                .brand(cap(clean(request.getBrand()), 200))
                .composition(cap(clean(request.getComposition()), 1000))
                .strength(cap(strength, 100))
                .form(cap(form, 60))
                .category(cap(clean(request.getCategory()), 100))
                .manufacturer(cap(clean(request.getManufacturer()), 200))
                .tenantId(tenantId)
                .isActive(request.getIsActive() == null || Boolean.TRUE.equals(request.getIsActive()))
                .isInsurancePayable(request.getIsInsurancePayable() == null || Boolean.TRUE.equals(request.getIsInsurancePayable()))
                .createdBy(currentActor())
                .updatedBy(currentActor())
                .build();

        med = medicineRepository.save(med);
        writeAudit(tenantId, med.getId(), med.getName(), "CREATE",
                "Created medicine: " + med.getName() + " " + (med.getStrength() != null ? med.getStrength() : "") + " (" + med.getForm() + ")");
        return medicineMapper.toResponse(med);
    }

    @Transactional
    public MedicineResponse updateMedicine(Long id, MedicineRequest request) {
        Long tenantId = requireTenantId();
        Medicine med = medicineRepository.findByIdForTenant(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", id));

        // Legacy shared catalog rows (tenantId == null) cannot be overwritten cross-tenant by a hospital admin
        if (med.getTenantId() != null && !med.getTenantId().equals(tenantId)) {
            throw new AccessDeniedException("You cannot modify a medicine belonging to another hospital.");
        }

        String name = request.getName().trim();
        String strength = clean(request.getStrength());
        String form = normalizeForm(request.getForm());

        Optional<Medicine> dup = medicineRepository.findDuplicate(tenantId, name, strength != null ? strength : "", form);
        if (dup.isPresent() && !dup.get().getId().equals(id)) {
            throw new DuplicateResourceException("Medicine", "name",
                    name + (strength != null ? " " + strength : "") + " (" + form + ")");
        }

        med.setName(cap(name, 200));
        med.setGenericName(cap(clean(request.getGenericName()), 200));
        med.setBrand(cap(clean(request.getBrand()), 200));
        med.setComposition(cap(clean(request.getComposition()), 1000));
        med.setStrength(cap(strength, 100));
        med.setForm(cap(form, 60));
        med.setCategory(cap(clean(request.getCategory()), 100));
        med.setManufacturer(cap(clean(request.getManufacturer()), 200));
        if (request.getIsActive() != null) med.setIsActive(request.getIsActive());
        if (request.getIsInsurancePayable() != null) med.setIsInsurancePayable(request.getIsInsurancePayable());
        if (med.getTenantId() == null) med.setTenantId(tenantId);
        med.setUpdatedBy(currentActor());

        med = medicineRepository.save(med);
        writeAudit(tenantId, med.getId(), med.getName(), "UPDATE",
                "Updated medicine details: " + med.getName() + " " + (med.getStrength() != null ? med.getStrength() : "") + " (" + med.getForm() + ")");
        return medicineMapper.toResponse(med);
    }

    @Transactional
    public MedicineResponse setMedicineActive(Long id, boolean active) {
        Long tenantId = requireTenantId();
        Medicine med = medicineRepository.findByIdForTenant(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", id));

        if (med.getTenantId() != null && !med.getTenantId().equals(tenantId)) {
            throw new AccessDeniedException("You cannot modify a medicine belonging to another hospital.");
        }
        med.setIsActive(active);
        med.setUpdatedBy(currentActor());
        med = medicineRepository.save(med);

        writeAudit(tenantId, med.getId(), med.getName(), active ? "ACTIVATE" : "DEACTIVATE",
                (active ? "Activated" : "Deactivated") + " medicine: " + med.getName());
        return medicineMapper.toResponse(med);
    }

    // ─── Bulk Excel / CSV Import ─────────────────────────────────────────────

    @Transactional
    public Map<String, Object> bulkImportMedicines(List<MedicineRequest> requests) {
        Long tenantId = requireTenantId();
        if (requests == null || requests.isEmpty()) {
            throw new IllegalArgumentException("No medicines provided to import.");
        }
        if (requests.size() > MAX_BULK_IMPORT) {
            throw new IllegalArgumentException("Maximum " + MAX_BULK_IMPORT + " medicines can be imported at once.");
        }

        // Preload existing keys for fast O(1) duplicate detection
        List<Medicine> existingAll = medicineRepository.listForTenant(tenantId, null, null, null, null);
        Set<String> existingKeys = new HashSet<>();
        for (Medicine m : existingAll) {
            existingKeys.add(dedupKey(m.getName(), m.getStrength(), m.getForm()));
        }

        Set<String> seenInFile = new HashSet<>();
        List<Medicine> toSave = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int skipped = 0;
        String actor = currentActor();

        for (int i = 0; i < requests.size(); i++) {
            MedicineRequest req = requests.get(i);
            int rowNum = i + 1;
            if (req == null || !StringUtils.hasText(req.getName())) {
                errors.add("Row " + rowNum + ": Medicine name is required.");
                skipped++;
                continue;
            }
            String name = req.getName().trim();
            if (name.length() < 2 || name.length() > 200) {
                errors.add("Row " + rowNum + " (\"" + name + "\"): Name must be between 2 and 200 characters.");
                skipped++;
                continue;
            }
            String strength = clean(req.getStrength());
            String form = normalizeForm(req.getForm());
            String key = dedupKey(name, strength, form);

            if (!seenInFile.add(key)) {
                errors.add("Row " + rowNum + " (\"" + name + "\"): Duplicate row in file.");
                skipped++;
                continue;
            }
            if (existingKeys.contains(key)) {
                skipped++;
                continue;
            }

            Medicine med = Medicine.builder()
                    .name(cap(name, 200))
                    .genericName(cap(clean(req.getGenericName()), 200))
                    .brand(cap(clean(req.getBrand()), 200))
                    .composition(cap(clean(req.getComposition()), 1000))
                    .strength(cap(strength, 100))
                    .form(cap(form, 60))
                    .category(cap(clean(req.getCategory()), 100))
                    .manufacturer(cap(clean(req.getManufacturer()), 200))
                    .tenantId(tenantId)
                    .isActive(req.getIsActive() == null || Boolean.TRUE.equals(req.getIsActive()))
                    .isInsurancePayable(req.getIsInsurancePayable() == null || Boolean.TRUE.equals(req.getIsInsurancePayable()))
                    .createdBy(actor)
                    .updatedBy(actor)
                    .build();
            toSave.add(med);
            existingKeys.add(key);
        }

        if (!toSave.isEmpty()) {
            medicineRepository.saveAll(toSave);
        }

        writeAudit(tenantId, null, "Bulk Import", "IMPORT",
                "Imported " + toSave.size() + " medicine(s), skipped " + skipped + ", errors " + errors.size());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("created", toSave.size());
        summary.put("skipped", skipped);
        summary.put("errors", errors);
        return summary;
    }

    private String dedupKey(String name, String strength, String form) {
        String n = name != null ? name.trim().toLowerCase() : "";
        String s = strength != null ? strength.trim().toLowerCase() : "";
        String f = form != null ? form.trim().toLowerCase() : "tablet";
        return n + "|" + s + "|" + f;
    }
}
