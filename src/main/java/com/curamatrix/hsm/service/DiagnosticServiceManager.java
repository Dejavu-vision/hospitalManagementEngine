package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.DiagnosticDomain;
import com.curamatrix.hsm.enums.DiagnosticOrderStatus;
import com.curamatrix.hsm.enums.PaymentMethod;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import com.curamatrix.hsm.security.SecurityAccessHelper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class DiagnosticServiceManager {

    private final DiagnosticCategoryRepository categoryRepo;
    private final DiagnosticServiceRepository serviceRepo;
    private final DiagnosticOrderRepository orderRepo;
    private final DiagnosticStudyFileRepository fileRepo;
    private final DiagnosticReportRepository reportRepo;
    private final DiagnosticAuditLogRepository auditRepo;
    private final DepartmentRepository departmentRepo;
    private final PatientRepository patientRepo;
    private final AppointmentRepository appointmentRepo;
    private final IpdAdmissionRepository ipdAdmissionRepo;
    private final DiagnosisRepository diagnosisRepo;
    private final DoctorRepository doctorRepo;
    private final UserRepository userRepo;
    private final BillingRepository billingRepo;
    private final BillingItemRepository billingItemRepo;
    private final PaymentRepository paymentRepo;
    private final ObjectMapper objectMapper;

    private static final long MAX_FILE_SIZE = 25L * 1024 * 1024; // 25 MB
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "pdf", "dcm", "dicom");
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "application/pdf",
            "application/dicom", "application/octet-stream"
    );

    private Long requireTenantId() {
        Long t = TenantContext.getTenantId();
        if (t == null) throw new IllegalStateException("Hospital tenant context is required.");
        return t;
    }

    private String currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }

    private void audit(Long tenantId, String type, Long entityId, String action, String details) {
        try {
            DiagnosticAuditLog entry = DiagnosticAuditLog.builder()
                    .entityType(type)
                    .entityId(entityId)
                    .action(action)
                    .actorEmail(currentActor())
                    .details(details)
                    .build();
            entry.setTenantId(tenantId);
            auditRepo.save(entry);
        } catch (Exception e) {
            log.warn("Diagnostic audit write skipped: {}", e.getMessage());
        }
    }

    private String clean(String v) {
        if (v == null) return null;
        String s = v.trim();
        return s.isEmpty() ? null : s;
    }

    private Map<String, BigDecimal> parseDeptPrices(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<>() {});
            Map<String, BigDecimal> out = new LinkedHashMap<>();
            raw.forEach((k, v) -> {
                if (v != null && !String.valueOf(v).isBlank()) {
                    try {
                        out.put(k, new BigDecimal(String.valueOf(v).trim()));
                    } catch (NumberFormatException ignored) {}
                }
            });
            return out;
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String writeDeptPrices(Object deptPricesObj) {
        if (deptPricesObj == null) return null;
        try {
            if (deptPricesObj instanceof Map<?, ?> map) {
                Map<String, BigDecimal> sanitized = new LinkedHashMap<>();
                map.forEach((k, v) -> {
                    if (k != null && v != null && !String.valueOf(v).isBlank()) {
                        BigDecimal price = new BigDecimal(String.valueOf(v).trim());
                        if (price.compareTo(BigDecimal.ZERO) < 0) {
                            throw new IllegalArgumentException("Department price cannot be negative.");
                        }
                        sanitized.put(String.valueOf(k), price);
                    }
                });
                return sanitized.isEmpty() ? null : objectMapper.writeValueAsString(sanitized);
            }
            return null;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            return null;
        }
    }

    // ─── Categories & Subcategories ──────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listCategories(DiagnosticDomain domain) {
        Long tenantId = requireTenantId();
        List<DiagnosticCategory> list = domain != null
                ? categoryRepo.findByTenantIdAndDomainOrderByDisplayOrderAscNameAsc(tenantId, domain)
                : categoryRepo.findByTenantIdOrderByDomainAscDisplayOrderAscNameAsc(tenantId);
        return list.stream().map(this::mapCategory).toList();
    }

    @Transactional
    public Map<String, Object> createCategory(Map<String, Object> req) {
        Long tenantId = requireTenantId();
        String domainStr = clean(asStr(req.get("domain")));
        String name = clean(asStr(req.get("name")));
        String code = clean(asStr(req.get("code")));
        if (domainStr == null || name == null) {
            throw new IllegalArgumentException("Category domain and name are required.");
        }
        DiagnosticDomain domain = DiagnosticDomain.valueOf(domainStr.toUpperCase());
        if (code == null) {
            code = name.toUpperCase().replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
        } else {
            code = code.toUpperCase().replaceAll("[^A-Z0-9_-]+", "_");
        }
        if (categoryRepo.findByCodeIgnoreCaseAndTenantId(code, tenantId).isPresent()) {
            throw new DuplicateResourceException("DiagnosticCategory", "code", code);
        }

        DiagnosticCategory parent = null;
        Long parentId = asLong(req.get("parentCategoryId"));
        if (parentId != null) {
            parent = categoryRepo.findByIdAndTenantId(parentId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("DiagnosticCategory", "id", parentId));
        }

        DiagnosticCategory cat = DiagnosticCategory.builder()
                .domain(domain)
                .code(code)
                .name(name)
                .parentCategory(parent)
                .description(clean(asStr(req.get("description"))))
                .displayOrder(asInt(req.get("displayOrder"), 0))
                .active(true)
                .build();
        cat.setTenantId(tenantId);
        cat = categoryRepo.save(cat);
        audit(tenantId, "CATEGORY", cat.getId(), "CATEGORY_CREATE", "Created category: " + cat.getName() + " (" + domain + ")");
        return mapCategory(cat);
    }

    @Transactional
    public Map<String, Object> seedStandardTaxonomy() {
        return seedStandardTaxonomyForTenant(requireTenantId());
    }

    @Transactional
    public Map<String, Object> seedStandardTaxonomyForTenant(Long tenantId) {
        int categoriesCreated = 0;
        int servicesCreated = 0;
        Map<String, DiagnosticCategory> catByCode = new HashMap<>();

        ClassPathResource res = new ClassPathResource("seed/diagnostic_master_catalogue.json");
        if (!res.exists()) {
            throw new IllegalStateException("seed/diagnostic_master_catalogue.json not found on classpath.");
        }

        try (InputStream in = res.getInputStream()) {
            JsonNode root = objectMapper.readTree(in);
            JsonNode catsNode = root.path("categories");
            if (catsNode.isArray()) {
                for (JsonNode c : catsNode) {
                    String code = c.path("code").asText("").trim();
                    String name = c.path("name").asText("").trim();
                    String domStr = c.path("domain").asText("").trim();
                    if (code.isEmpty() || name.isEmpty() || domStr.isEmpty()) continue;
                    String parentCode = c.path("parentCode").isNull() ? null : c.path("parentCode").asText(null);
                    DiagnosticCategory parent = (parentCode != null && !parentCode.isBlank())
                            ? catByCode.getOrDefault(parentCode, categoryRepo.findByCodeIgnoreCaseAndTenantId(parentCode, tenantId).orElse(null))
                            : null;
                    DiagnosticDomain dom = DiagnosticDomain.valueOf(domStr);
                    String desc = c.path("description").asText(null);
                    int order = c.path("displayOrder").asInt(0);

                    Optional<DiagnosticCategory> existing = categoryRepo.findByCodeIgnoreCaseAndTenantId(code, tenantId);
                    DiagnosticCategory cat;
                    if (existing.isPresent()) {
                        cat = existing.get();
                    } else {
                        cat = DiagnosticCategory.builder()
                                .domain(dom).code(code).name(name).parentCategory(parent)
                                .description(desc).displayOrder(order).active(true).build();
                        cat.setTenantId(tenantId);
                        cat = categoryRepo.save(cat);
                        categoriesCreated++;
                    }
                    catByCode.put(code, cat);
                }
            }

            JsonNode svcsNode = root.path("services");
            if (svcsNode.isArray()) {
                for (JsonNode s : svcsNode) {
                    String code = s.path("code").asText("").trim().toUpperCase();
                    String name = s.path("name").asText("").trim();
                    String domStr = s.path("domain").asText("").trim();
                    if (code.isEmpty() || name.isEmpty() || domStr.isEmpty()) continue;
                    if (serviceRepo.findByCodeIgnoreCaseAndTenantId(code, tenantId).isPresent()) continue;

                    DiagnosticDomain dom = DiagnosticDomain.valueOf(domStr);
                    String catCode = s.path("categoryCode").asText("").trim();
                    DiagnosticCategory cat = catByCode.getOrDefault(catCode,
                            categoryRepo.findByCodeIgnoreCaseAndTenantId(catCode, tenantId).orElse(null));

                    DiagnosticService svc = DiagnosticService.builder()
                            .domain(dom)
                            .category(cat)
                            .code(code)
                            .name(name)
                            .modality(clean(s.path("modality").asText(null)))
                            .bodyPart(clean(s.path("bodyPart").asText(null)))
                            .description(clean(s.path("description").asText(null)))
                            .basePrice(BigDecimal.ZERO)
                            .requiresDicom(s.path("requiresDicom").asBoolean(dom == DiagnosticDomain.RADIOLOGY_IMAGING))
                            .turnaroundTime(clean(s.path("tat").asText(null)))
                            .sampleInstructions(clean(s.path("sampleInstructions").asText(null)))
                            .preparationInstructions(clean(s.path("prep").asText(null)))
                            .active(true)
                            .createdBy(currentActor())
                            .updatedBy(currentActor())
                            .build();
                    svc.setTenantId(tenantId);
                    serviceRepo.save(svc);
                    servicesCreated++;
                }
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to load diagnostic_master_catalogue.json: " + e.getMessage(), e);
        }

        if (categoriesCreated > 0 || servicesCreated > 0) {
            audit(tenantId, "CATALOGUE", null, "SEED_TAXONOMY",
                    "Seeded diagnostic master catalogue (prices initialized to 0). Categories created: "
                            + categoriesCreated + ", Services created: " + servicesCreated);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("categoriesCreated", categoriesCreated);
        out.put("servicesCreated", servicesCreated);
        out.put("message", servicesCreated > 0
                ? ("Loaded " + servicesCreated + " diagnostic service(s) across " + categoriesCreated + " new category/subcategory record(s). Please configure hospital-specific prices.")
                : "Master diagnostic catalogue is already up to date.");
        return out;
    }

    // ─── Services CRUD ───────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listServices(DiagnosticDomain domain, Boolean activeOnly, String search, Long categoryId) {
        return listServices(domain, activeOnly, search, categoryId, null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listServices(DiagnosticDomain domain, Boolean activeOnly, String search, Long categoryId, String categoryCode) {
        Long tenantId = requireTenantId();
        List<DiagnosticService> list;
        if (domain != null) {
            list = Boolean.TRUE.equals(activeOnly)
                    ? serviceRepo.findByTenantIdAndDomainAndActiveTrueOrderByNameAsc(tenantId, domain)
                    : serviceRepo.findByTenantIdAndDomainOrderByNameAsc(tenantId, domain);
        } else {
            list = serviceRepo.findByTenantIdOrderByDomainAscNameAsc(tenantId);
            if (Boolean.TRUE.equals(activeOnly)) {
                list = list.stream().filter(DiagnosticService::isActive).toList();
            }
        }

        if (categoryId != null) {
            list = list.stream().filter(s -> s.getCategory() != null && (
                    categoryId.equals(s.getCategory().getId()) ||
                    (s.getCategory().getParentCategory() != null && categoryId.equals(s.getCategory().getParentCategory().getId()))
            )).toList();
        }
        String cc = clean(categoryCode);
        if (cc != null) {
            String ccUp = cc.toUpperCase();
            list = list.stream().filter(s -> s.getCategory() != null && (
                    ccUp.equalsIgnoreCase(s.getCategory().getCode()) ||
                    (s.getCategory().getParentCategory() != null && ccUp.equalsIgnoreCase(s.getCategory().getParentCategory().getCode()))
            )).toList();
        }

        String q = clean(search);
        if (q != null) {
            String ql = q.toLowerCase();
            list = list.stream().filter(s ->
                    (s.getName() != null && s.getName().toLowerCase().contains(ql)) ||
                    (s.getCode() != null && s.getCode().toLowerCase().contains(ql)) ||
                    (s.getModality() != null && s.getModality().toLowerCase().contains(ql)) ||
                    (s.getBodyPart() != null && s.getBodyPart().toLowerCase().contains(ql)) ||
                    (s.getDescription() != null && s.getDescription().toLowerCase().contains(ql)) ||
                    (s.getCategory() != null && s.getCategory().getName() != null && s.getCategory().getName().toLowerCase().contains(ql))
            ).toList();
        }
        return list.stream().map(this::mapService).toList();
    }

    @Transactional
    public Map<String, Object> saveService(Long id, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        String name = clean(asStr(req.get("name")));
        String code = clean(asStr(req.get("code")));
        String domainStr = clean(asStr(req.get("domain")));
        if (name == null || code == null || domainStr == null) {
            throw new IllegalArgumentException("Service name, code, and domain are required.");
        }
        DiagnosticDomain domain = DiagnosticDomain.valueOf(domainStr.toUpperCase());
        code = code.toUpperCase().replaceAll("[^A-Z0-9_-]+", "_");

        BigDecimal basePrice = BigDecimal.ZERO;
        if (req.get("basePrice") != null && !String.valueOf(req.get("basePrice")).isBlank()) {
            basePrice = new BigDecimal(String.valueOf(req.get("basePrice")).trim());
            if (basePrice.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Base price cannot be negative.");
            }
        }

        // Duplicate prevention
        Optional<DiagnosticService> byCode = serviceRepo.findByCodeIgnoreCaseAndTenantId(code, tenantId);
        if (byCode.isPresent() && (id == null || !byCode.get().getId().equals(id))) {
            throw new DuplicateResourceException("DiagnosticService", "code", code);
        }
        Optional<DiagnosticService> byName = serviceRepo.findByNameIgnoreCaseAndDomainAndTenantId(name, domain, tenantId);
        if (byName.isPresent() && (id == null || !byName.get().getId().equals(id))) {
            throw new DuplicateResourceException("DiagnosticService", "name", name);
        }

        DiagnosticService svc = id != null
                ? serviceRepo.findByIdAndTenantId(id, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("DiagnosticService", "id", id))
                : DiagnosticService.builder().createdBy(currentActor()).build();

        Long categoryId = asLong(req.get("categoryId"));
        DiagnosticCategory cat = null;
        if (categoryId != null) {
            cat = categoryRepo.findByIdAndTenantId(categoryId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("DiagnosticCategory", "id", categoryId));
        }
        Long deptId = asLong(req.get("departmentId"));
        Department dept = null;
        if (deptId != null) {
            dept = departmentRepo.findByIdAndTenantId(deptId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Department", "id", deptId));
        }

        svc.setTenantId(tenantId);
        svc.setDomain(domain);
        svc.setCategory(cat);
        svc.setDepartment(dept);
        svc.setCode(code);
        svc.setName(name);
        svc.setModality(clean(asStr(req.get("modality"))));
        svc.setBodyPart(clean(asStr(req.get("bodyPart"))));
        svc.setDescription(clean(asStr(req.get("description"))));
        svc.setBasePrice(basePrice);
        if (req.containsKey("departmentPrices")) {
            svc.setDepartmentPricesJson(writeDeptPrices(req.get("departmentPrices")));
        }
        svc.setRequiresDicom(req.get("requiresDicom") != null
                ? Boolean.TRUE.equals(req.get("requiresDicom"))
                : domain == DiagnosticDomain.RADIOLOGY_IMAGING);
        if (req.get("fulfillmentType") != null && !String.valueOf(req.get("fulfillmentType")).isBlank()) {
            String ft = String.valueOf(req.get("fulfillmentType")).trim().toUpperCase();
            if (Set.of("IN_HOUSE", "OUTSOURCED", "EXTERNAL").contains(ft)) {
                svc.setFulfillmentType(ft);
            }
        } else if (svc.getFulfillmentType() == null || svc.getFulfillmentType().isBlank()) {
            svc.setFulfillmentType("IN_HOUSE");
        }
        if (req.containsKey("partnerLabName")) {
            svc.setPartnerLabName(clean(asStr(req.get("partnerLabName"))));
        }
        svc.setTurnaroundTime(clean(asStr(req.get("turnaroundTime"))));
        svc.setSampleInstructions(clean(asStr(req.get("sampleInstructions"))));
        svc.setPreparationInstructions(clean(asStr(req.get("preparationInstructions"))));
        if (req.get("active") != null) {
            svc.setActive(Boolean.TRUE.equals(req.get("active")));
        }
        svc.setUpdatedBy(currentActor());

        svc = serviceRepo.save(svc);
        audit(tenantId, "SERVICE", svc.getId(), id == null ? "SERVICE_CREATE" : "SERVICE_UPDATE",
                (id == null ? "Created " : "Updated ") + svc.getName() + " (" + svc.getCode() + "), price=" + svc.getBasePrice());
        return mapService(svc);
    }

    @Transactional
    public Map<String, Object> setServiceActive(Long id, boolean active) {
        Long tenantId = requireTenantId();
        DiagnosticService svc = serviceRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticService", "id", id));
        svc.setActive(active);
        svc.setUpdatedBy(currentActor());
        svc = serviceRepo.save(svc);
        audit(tenantId, "SERVICE", svc.getId(), active ? "SERVICE_ACTIVATE" : "SERVICE_DEACTIVATE",
                (active ? "Activated " : "Deactivated ") + svc.getName());
        return mapService(svc);
    }

    @Transactional
    public Map<String, Object> bulkSetServiceActive(List<Long> ids, boolean active) {
        Long tenantId = requireTenantId();
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("At least one service ID is required.");
        }
        int updated = 0;
        for (Long id : ids) {
            if (id == null) continue;
            Optional<DiagnosticService> opt = serviceRepo.findByIdAndTenantId(id, tenantId);
            if (opt.isPresent()) {
                DiagnosticService svc = opt.get();
                svc.setActive(active);
                svc.setUpdatedBy(currentActor());
                serviceRepo.save(svc);
                updated++;
            }
        }
        audit(tenantId, "CATALOGUE", null, active ? "BULK_ACTIVATE" : "BULK_DEACTIVATE",
                (active ? "Bulk activated " : "Bulk deactivated ") + updated + " diagnostic service(s).");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        out.put("active", active);
        return out;
    }

    @Transactional
    public void deleteService(Long id) {
        Long tenantId = requireTenantId();
        DiagnosticService svc = serviceRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticService", "id", id));
        if (orderRepo.existsByServiceIdAndTenantId(id, tenantId)) {
            throw new IllegalStateException(
                    "Cannot delete '" + svc.getName() + "' because it is referenced in existing orders. Please deactivate it instead.");
        }
        try {
            serviceRepo.delete(svc);
            serviceRepo.flush();
            audit(tenantId, "SERVICE", id, "SERVICE_DELETE",
                    "Deleted diagnostic service " + svc.getName() + " (" + svc.getCode() + ")");
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw new IllegalStateException(
                    "Cannot delete '" + svc.getName() + "' because it is referenced in existing records. Please deactivate it instead.");
        }
    }

    @Transactional
    public Map<String, Object> bulkDeleteServices(List<Long> ids) {
        Long tenantId = requireTenantId();
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("At least one service ID is required.");
        }
        int deleted = 0;
        List<String> skipped = new ArrayList<>();
        for (Long id : ids) {
            if (id == null) continue;
            Optional<DiagnosticService> opt = serviceRepo.findByIdAndTenantId(id, tenantId);
            if (opt.isEmpty()) continue;
            DiagnosticService svc = opt.get();
            if (orderRepo.existsByServiceIdAndTenantId(id, tenantId)) {
                skipped.add(svc.getName());
                continue;
            }
            try {
                serviceRepo.delete(svc);
                serviceRepo.flush();
                deleted++;
            } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                skipped.add(svc.getName());
            }
        }
        if (deleted > 0) {
            audit(tenantId, "CATALOGUE", null, "BULK_DELETE",
                    "Bulk deleted " + deleted + " diagnostic service(s)."
                            + (!skipped.isEmpty() ? " Skipped (in use): " + skipped.size() : ""));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", deleted);
        out.put("skipped", skipped.size());
        out.put("skippedNames", skipped);
        return out;
    }

    @Transactional
    public Map<String, Object> bulkUpdateServices(Map<String, Object> req) {
        Long tenantId = requireTenantId();
        @SuppressWarnings("unchecked")
        List<Object> rawIds = req.get("ids") instanceof List<?> l ? (List<Object>) l : List.of();
        if (rawIds.isEmpty()) {
            throw new IllegalArgumentException("At least one service ID is required.");
        }

        String priceMode = clean(asStr(req.get("priceMode")));
        if (priceMode == null) priceMode = "NONE";
        else priceMode = priceMode.toUpperCase();

        BigDecimal priceValue = null;
        if (!"NONE".equals(priceMode)) {
            String pvStr = clean(asStr(req.get("priceValue")));
            if (pvStr == null) {
                throw new IllegalArgumentException("Price adjustment value is required.");
            }
            priceValue = new BigDecimal(pvStr);
            if (priceValue.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Price adjustment value cannot be negative.");
            }
            if ("PERCENT_DEC".equals(priceMode) && priceValue.compareTo(new BigDecimal("100")) > 0) {
                throw new IllegalArgumentException("Percentage decrease cannot exceed 100%.");
            }
        }

        String activeMode = clean(asStr(req.get("activeMode")));
        if (activeMode == null) activeMode = "KEEP";
        else activeMode = activeMode.toUpperCase();

        String dicomMode = clean(asStr(req.get("dicomMode")));
        if (dicomMode == null) dicomMode = "KEEP";
        else dicomMode = dicomMode.toUpperCase();

        Long categoryId = asLong(req.get("categoryId"));
        DiagnosticCategory targetCat = null;
        if (categoryId != null) {
            targetCat = categoryRepo.findByIdAndTenantId(categoryId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("DiagnosticCategory", "id", categoryId));
        }

        String turnaroundTime = clean(asStr(req.get("turnaroundTime")));
        String preparationInstructions = clean(asStr(req.get("preparationInstructions")));
        String sampleInstructions = clean(asStr(req.get("sampleInstructions")));

        int updated = 0;
        for (Object rawId : rawIds) {
            Long id = asLong(rawId);
            if (id == null) continue;
            Optional<DiagnosticService> opt = serviceRepo.findByIdAndTenantId(id, tenantId);
            if (opt.isEmpty()) continue;
            DiagnosticService svc = opt.get();

            if (!"NONE".equals(priceMode) && priceValue != null) {
                BigDecimal current = svc.getBasePrice() != null ? svc.getBasePrice() : BigDecimal.ZERO;
                BigDecimal next = current;
                if ("FIXED".equals(priceMode)) {
                    next = priceValue;
                } else if ("PERCENT_INC".equals(priceMode)) {
                    next = current.multiply(BigDecimal.ONE.add(priceValue.divide(new BigDecimal("100"), 6, java.math.RoundingMode.HALF_UP)))
                            .setScale(2, java.math.RoundingMode.HALF_UP);
                } else if ("PERCENT_DEC".equals(priceMode)) {
                    next = current.multiply(BigDecimal.ONE.subtract(priceValue.divide(new BigDecimal("100"), 6, java.math.RoundingMode.HALF_UP)))
                            .max(BigDecimal.ZERO)
                            .setScale(2, java.math.RoundingMode.HALF_UP);
                }
                svc.setBasePrice(next);
            }

            if ("ENABLE".equals(activeMode)) svc.setActive(true);
            else if ("DISABLE".equals(activeMode)) svc.setActive(false);

            if ("ENABLE".equals(dicomMode)) svc.setRequiresDicom(true);
            else if ("DISABLE".equals(dicomMode)) svc.setRequiresDicom(false);

            if (targetCat != null) svc.setCategory(targetCat);
            if (turnaroundTime != null) svc.setTurnaroundTime(turnaroundTime);
            if (preparationInstructions != null) svc.setPreparationInstructions(preparationInstructions);
            if (sampleInstructions != null) svc.setSampleInstructions(sampleInstructions);

            svc.setUpdatedBy(currentActor());
            serviceRepo.save(svc);
            updated++;
        }

        audit(tenantId, "CATALOGUE", null, "BULK_UPDATE",
                String.format("Bulk edited %d diagnostic service(s) (priceMode=%s, activeMode=%s, dicomMode=%s%s).",
                        updated, priceMode, activeMode, dicomMode,
                        targetCat != null ? ", category=" + targetCat.getName() : ""));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        return out;
    }

    @Transactional
    public Map<String, Object> bulkImportServices(Map<String, Object> req) {
        Long tenantId = requireTenantId();
        boolean updateExisting = Boolean.TRUE.equals(req.get("updateExisting"));
        String defaultDomainStr = clean(asStr(req.get("defaultDomain")));
        DiagnosticDomain defaultDomain = defaultDomainStr != null
                ? DiagnosticDomain.valueOf(defaultDomainStr.toUpperCase())
                : DiagnosticDomain.RADIOLOGY_IMAGING;

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = req.get("rows") instanceof List<?> l
                ? (List<Map<String, Object>>) l
                : List.of();
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("No rows provided for import.");
        }

        int created = 0, updated = 0, skipped = 0, failed = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        Set<String> seenCodes = new HashSet<>();

        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            int rowNum = i + 2; // Excel row index (1-based header)
            try {
                String name = clean(asStr(row.get("name")));
                String code = clean(asStr(row.get("code")));
                if (name == null || code == null) {
                    throw new IllegalArgumentException("Both service name and code are required.");
                }
                code = code.toUpperCase().replaceAll("[^A-Z0-9_-]+", "_");
                if (!seenCodes.add(code)) {
                    skipped++;
                    continue;
                }

                String domStr = clean(asStr(row.get("domain")));
                DiagnosticDomain dom = defaultDomain;
                if (domStr != null) {
                    String norm = domStr.toUpperCase().replaceAll("[^A-Z]+", "_");
                    if (norm.contains("RADIOLOGY") || norm.contains("IMAGING")) dom = DiagnosticDomain.RADIOLOGY_IMAGING;
                    else if (norm.contains("OTHER") || norm.contains("CARDIAC") || norm.contains("NEURO") || norm.contains("PULM")) dom = DiagnosticDomain.OTHER_DIAGNOSTICS;
                    else {
                        try { dom = DiagnosticDomain.valueOf(norm); } catch (Exception ignored) { dom = defaultDomain; }
                    }
                }

                BigDecimal price = BigDecimal.ZERO;
                Object rawPrice = row.get("basePrice");
                if (rawPrice != null && !String.valueOf(rawPrice).isBlank()) {
                    price = new BigDecimal(String.valueOf(rawPrice).replaceAll("[^0-9.-]", "").trim());
                    if (price.compareTo(BigDecimal.ZERO) < 0) {
                        throw new IllegalArgumentException("Price cannot be negative.");
                    }
                }

                // Resolve / auto-create parent category & subcategory dynamically
                String parentCatName = clean(asStr(row.get("parentCategory")));
                String subCatName = clean(asStr(row.get("category")));
                DiagnosticCategory parentCat = null;
                if (parentCatName != null) {
                    String pCode = parentCatName.toUpperCase().replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
                    final DiagnosticDomain fDom = dom;
                    final String fPName = parentCatName;
                    parentCat = categoryRepo.findByCodeIgnoreCaseAndTenantId(pCode, tenantId).orElseGet(() -> {
                        DiagnosticCategory c = DiagnosticCategory.builder()
                                .domain(fDom).code(pCode).name(fPName).displayOrder(50).active(true).build();
                        c.setTenantId(tenantId);
                        return categoryRepo.save(c);
                    });
                }
                DiagnosticCategory cat = parentCat;
                if (subCatName != null) {
                    String cCode = subCatName.toUpperCase().replaceAll("[^A-Z0-9]+", "_").replaceAll("^_|_$", "");
                    final DiagnosticDomain fDom = dom;
                    final String fCName = subCatName;
                    final DiagnosticCategory fParent = parentCat;
                    cat = categoryRepo.findByCodeIgnoreCaseAndTenantId(cCode, tenantId).orElseGet(() -> {
                        DiagnosticCategory c = DiagnosticCategory.builder()
                                .domain(fDom).code(cCode).name(fCName).parentCategory(fParent).displayOrder(50).active(true).build();
                        c.setTenantId(tenantId);
                        return categoryRepo.save(c);
                    });
                }

                Optional<DiagnosticService> existing = serviceRepo.findByCodeIgnoreCaseAndTenantId(code, tenantId);
                if (existing.isPresent()) {
                    if (!updateExisting) {
                        skipped++;
                        continue;
                    }
                    DiagnosticService svc = existing.get();
                    svc.setName(name);
                    svc.setDomain(dom);
                    if (cat != null) svc.setCategory(cat);
                    svc.setModality(clean(asStr(row.get("modality"))));
                    svc.setBodyPart(clean(asStr(row.get("bodyPart"))));
                    svc.setDescription(clean(asStr(row.get("description"))));
                    svc.setBasePrice(price);
                    svc.setTurnaroundTime(clean(asStr(row.get("turnaroundTime"))));
                    svc.setSampleInstructions(clean(asStr(row.get("sampleInstructions"))));
                    svc.setPreparationInstructions(clean(asStr(row.get("preparationInstructions"))));
                    if (row.get("requiresDicom") != null) {
                        String rd = String.valueOf(row.get("requiresDicom")).trim().toLowerCase();
                        svc.setRequiresDicom(rd.equals("true") || rd.equals("yes") || rd.equals("1"));
                    }
                    if (row.get("active") != null) {
                        String ac = String.valueOf(row.get("active")).trim().toLowerCase();
                        svc.setActive(!(ac.equals("false") || ac.equals("no") || ac.equals("0") || ac.equals("inactive")));
                    }
                    svc.setUpdatedBy(currentActor());
                    serviceRepo.save(svc);
                    updated++;
                } else {
                    String rdStr = row.get("requiresDicom") != null ? String.valueOf(row.get("requiresDicom")).trim().toLowerCase() : "";
                    boolean reqDicom = rdStr.isEmpty()
                            ? dom == DiagnosticDomain.RADIOLOGY_IMAGING
                            : (rdStr.equals("true") || rdStr.equals("yes") || rdStr.equals("1"));
                    String acStr = row.get("active") != null ? String.valueOf(row.get("active")).trim().toLowerCase() : "true";
                    boolean isAct = !(acStr.equals("false") || acStr.equals("no") || acStr.equals("0") || acStr.equals("inactive"));

                    DiagnosticService svc = DiagnosticService.builder()
                            .domain(dom)
                            .category(cat)
                            .code(code)
                            .name(name)
                            .modality(clean(asStr(row.get("modality"))))
                            .bodyPart(clean(asStr(row.get("bodyPart"))))
                            .description(clean(asStr(row.get("description"))))
                            .basePrice(price)
                            .requiresDicom(reqDicom)
                            .turnaroundTime(clean(asStr(row.get("turnaroundTime"))))
                            .sampleInstructions(clean(asStr(row.get("sampleInstructions"))))
                            .preparationInstructions(clean(asStr(row.get("preparationInstructions"))))
                            .active(isAct)
                            .createdBy(currentActor())
                            .updatedBy(currentActor())
                            .build();
                    svc.setTenantId(tenantId);
                    serviceRepo.save(svc);
                    created++;
                }
            } catch (Exception e) {
                failed++;
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("row", rowNum);
                err.put("code", asStr(row.get("code")));
                err.put("error", e.getMessage());
                errors.add(err);
            }
        }

        audit(tenantId, "CATALOGUE", null, "BULK_IMPORT",
                String.format("Imported diagnostic services: created=%d, updated=%d, skipped=%d, failed=%d",
                        created, updated, skipped, failed));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("updated", updated);
        result.put("skipped", skipped);
        result.put("failed", failed);
        result.put("errors", errors);
        return result;
    }

    // ─── Diagnostic Orders ───────────────────────────────────────────────────

    @Transactional
    public List<Map<String, Object>> createOrdersBatch(Map<String, Object> req) {
        Long tenantId = requireTenantId();
        Long patientId = asLong(req.get("patientId"));
        if (patientId == null) throw new IllegalArgumentException("patientId is required.");
        Patient patient = patientRepo.findByIdAndTenantId(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));

        Appointment appt = null;
        Long apptId = asLong(req.get("appointmentId"));
        if (apptId != null) {
            appt = appointmentRepo.findByIdAndTenantId(apptId, tenantId).orElse(null);
        }

        IpdAdmission ipdAdmission = null;
        Long ipdAdmissionId = asLong(req.get("ipdAdmissionId"));
        if (ipdAdmissionId != null) {
            ipdAdmission = ipdAdmissionRepo.findByIdAndTenantId(ipdAdmissionId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("IpdAdmission", "id", ipdAdmissionId));
        }

        boolean isSupplementary = Boolean.TRUE.equals(req.get("supplementary"))
                || "true".equalsIgnoreCase(String.valueOf(req.get("supplementary")));
        String suppReason = clean(asStr(req.get("supplementaryReason")));

        Authentication callerAuth = SecurityContextHolder.getContext().getAuthentication();
        boolean isPrivilegedOrderer = callerAuth != null && callerAuth.getAuthorities().stream()
                .anyMatch(a -> Set.of("ROLE_DOCTOR", "ROLE_ADMIN", "ROLE_SUPER_ADMIN").contains(a.getAuthority()));
        if (!isPrivilegedOrderer && !isSupplementary) {
            throw new IllegalArgumentException("Receptionists must place supplementary radiology/diagnostic orders with an audit reason.");
        }
        if (isSupplementary && suppReason == null) {
            throw new IllegalArgumentException("A reason is required for supplementary radiology/diagnostic orders.");
        }
        if (appt == null && ipdAdmission == null && !isSupplementary) {
            throw new IllegalArgumentException("Either appointmentId (OPD encounter) or ipdAdmissionId (IPD admission) is required to place authorized diagnostic orders.");
        }

        Long consultationId = asLong(req.get("consultationId"));
        if (consultationId == null && appt != null) {
            consultationId = diagnosisRepo.findByAppointmentIdAndTenantId(appt.getId(), tenantId)
                    .map(Diagnosis::getId).orElse(null);
        }

        Doctor doctor = null;
        Long docId = asLong(req.get("doctorId"));
        if (docId != null) {
            doctor = doctorRepo.findByIdAndTenantId(docId, tenantId).orElse(null);
        }
        if (doctor == null) {
            Optional<User> uOpt = userRepo.findByEmail(currentActor());
            if (uOpt.isPresent()) {
                doctor = doctorRepo.findByUserIdAndTenantId(uOpt.get().getId(), tenantId).orElse(null);
            }
        }

        Long deptId = asLong(req.get("departmentId"));
        Department dept = null;
        if (deptId != null) {
            dept = departmentRepo.findByIdAndTenantId(deptId, tenantId).orElse(null);
        } else if (doctor != null && doctor.getDepartment() != null) {
            dept = doctor.getDepartment();
        }

        @SuppressWarnings("unchecked")
        List<Object> serviceIdsRaw = req.get("serviceIds") instanceof List<?> l ? (List<Object>) l : List.of();
        if (serviceIdsRaw.isEmpty()) {
            throw new IllegalArgumentException("At least one diagnostic service must be selected.");
        }

        String priority = clean(asStr(req.get("priority")));
        if (priority == null || !Set.of("ROUTINE", "URGENT", "STAT").contains(priority.toUpperCase())) {
            priority = "ROUTINE";
        } else {
            priority = priority.toUpperCase();
        }
        String reqFulfillment = clean(asStr(req.get("fulfillmentType")));
        String normalizedReqFt = (reqFulfillment != null && Set.of("IN_HOUSE", "OUTSOURCED", "EXTERNAL").contains(reqFulfillment.toUpperCase()))
                ? reqFulfillment.toUpperCase() : null;
        String reqPartnerLab = clean(asStr(req.get("partnerLabName")));

        // Duplicate order prevention for the same patient + encounter/admission (skip cross-visit check for walk-in supplementary orders)
        Set<Long> existingActiveSvcIds = new HashSet<>();
        if (apptId != null || ipdAdmissionId != null) {
            List<DiagnosticOrder> scopedExisting = orderRepo.listFiltered(tenantId, null, null, patientId, apptId, ipdAdmissionId);
            for (DiagnosticOrder eo : scopedExisting) {
                if (eo.getStatus() != DiagnosticOrderStatus.CANCELLED && eo.getService() != null) {
                    existingActiveSvcIds.add(eo.getService().getId());
                }
            }
        }
        Set<Long> requestSeenIds = new HashSet<>();

        String indication = clean(asStr(req.get("clinicalIndication")));
        long seqBase = orderRepo.countByTenantId(tenantId) + 1;
        String datePart = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);

        List<Map<String, Object>> created = new ArrayList<>();
        for (int i = 0; i < serviceIdsRaw.size(); i++) {
            Long sid = asLong(serviceIdsRaw.get(i));
            if (sid == null) continue;
            DiagnosticService svc = serviceRepo.findByIdAndTenantId(sid, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("DiagnosticService", "id", sid));
            if (!requestSeenIds.add(svc.getId())) {
                throw new IllegalArgumentException("Duplicate service '" + svc.getName() + "' in the same order request.");
            }
            if (existingActiveSvcIds.contains(svc.getId())) {
                throw new DuplicateResourceException("DiagnosticOrder", "service", svc.getName() + " is already ordered for this encounter/admission.");
            }

            String effFt = normalizedReqFt != null
                    ? normalizedReqFt
                    : (svc.getFulfillmentType() != null && !svc.getFulfillmentType().isBlank() ? svc.getFulfillmentType().toUpperCase() : "IN_HOUSE");
            String effPartner = reqPartnerLab != null ? reqPartnerLab : svc.getPartnerLabName();
            boolean isExternal = "EXTERNAL".equals(effFt);

            // Department-wise price resolution with fallback to basePrice (₹0 when EXTERNAL)
            BigDecimal price = BigDecimal.ZERO;
            if (!isExternal) {
                price = svc.getBasePrice() != null ? svc.getBasePrice() : BigDecimal.ZERO;
                if (dept != null) {
                    Map<String, BigDecimal> deptPrices = parseDeptPrices(svc.getDepartmentPricesJson());
                    if (deptPrices.containsKey(String.valueOf(dept.getId()))) {
                        price = deptPrices.get(String.valueOf(dept.getId()));
                    }
                }
            }

            String orderNumber = "DX-" + datePart + "-" + String.format("%04d", seqBase + i) + "-" + (UUID.randomUUID().toString().substring(0, 3).toUpperCase());
            DiagnosticOrder order = DiagnosticOrder.builder()
                    .orderNumber(orderNumber)
                    .patient(patient)
                    .appointment(appt)
                    .ipdAdmission(ipdAdmission)
                    .consultationId(consultationId)
                    .supplementary(isSupplementary)
                    .supplementaryReason(suppReason)
                    .doctor(doctor)
                    .service(svc)
                    .department(dept)
                    .domain(svc.getDomain())
                    .status(DiagnosticOrderStatus.ORDERED)
                    .priority(priority)
                    .clinicalIndication(indication)
                    .quotedPrice(price)
                    .paymentStatus(isExternal ? "NOT_REQUIRED" : "PENDING")
                    .fulfillmentType(effFt)
                    .partnerLabName(effPartner)
                    .orderedBy(currentActor())
                    .build();
            order.setTenantId(tenantId);
            order = orderRepo.save(order);
            audit(tenantId, "ORDER", order.getId(), isSupplementary ? "SUPPLEMENTARY_ORDER" : "ORDER_CREATE",
                    (isSupplementary ? "Supplementary order " : "Ordered ") + svc.getName() + " (" + effFt + ") for patient "
                            + patient.getFirstName() + " " + (patient.getLastName() != null ? patient.getLastName() : "")
                            + (suppReason != null ? " · Reason: " + suppReason : ""));
            created.add(mapOrder(order));
        }
        return created;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listOrders(DiagnosticDomain domain, DiagnosticOrderStatus status, Long patientId) {
        return listOrders(domain, status, patientId, null, null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listOrders(DiagnosticDomain domain, DiagnosticOrderStatus status,
                                                Long patientId, Long appointmentId, Long ipdAdmissionId) {
        Long tenantId = requireTenantId();
        List<DiagnosticOrder> list = orderRepo.listFiltered(tenantId, domain, status, patientId, appointmentId, ipdAdmissionId);
        return list.stream().map(this::mapOrder).toList();
    }

    @Transactional
    public Map<String, Object> updateOrderStatus(Long orderId, String statusStr, String reason) {
        Long tenantId = requireTenantId();
        DiagnosticOrder order = orderRepo.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticOrder", "id", orderId));
        if (order.getStatus() == DiagnosticOrderStatus.CANCELLED) {
            throw new IllegalArgumentException("Cancelled order cannot be modified or processed further.");
        }
        DiagnosticOrderStatus next = DiagnosticOrderStatus.valueOf(statusStr.trim().toUpperCase());
        order.setStatus(next);
        if (next == DiagnosticOrderStatus.CANCELLED && reason != null && !reason.isBlank()) {
            order.setCancellationReason(reason.trim());
        }
        order = orderRepo.save(order);
        audit(tenantId, "ORDER", order.getId(), next == DiagnosticOrderStatus.CANCELLED ? "ORDER_CANCEL" : "ORDER_STATUS",
                "Status changed to " + next + (reason != null ? (" · " + reason) : ""));
        return mapOrder(order);
    }

    @Transactional
    public Map<String, Object> updateOrderFulfillment(Long orderId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        DiagnosticOrder order = orderRepo.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticOrder", "id", orderId));

        if (order.getStatus() == DiagnosticOrderStatus.CANCELLED) {
            throw new IllegalArgumentException("Cannot change fulfillment for a cancelled order.");
        }
        BigDecimal existingPaid = order.getPaidAmount() != null ? order.getPaidAmount() : BigDecimal.ZERO;
        if (existingPaid.compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalArgumentException("Cannot change fulfillment after payment has already been collected.");
        }

        String rawFt = clean(asStr(req.get("fulfillmentType")));
        if (rawFt == null || !Set.of("IN_HOUSE", "OUTSOURCED", "EXTERNAL").contains(rawFt.toUpperCase())) {
            throw new IllegalArgumentException("Invalid fulfillmentType. Allowed: IN_HOUSE, OUTSOURCED, EXTERNAL.");
        }
        String nextFt = rawFt.toUpperCase();
        String nextPartner = "OUTSOURCED".equals(nextFt) ? clean(asStr(req.get("partnerLabName"))) : null;

        order.setFulfillmentType(nextFt);
        order.setPartnerLabName(nextPartner);

        if ("EXTERNAL".equals(nextFt)) {
            order.setQuotedPrice(BigDecimal.ZERO);
            order.setDiscountAmount(BigDecimal.ZERO);
            order.setPaymentStatus("NOT_REQUIRED");
        } else {
            DiagnosticService svc = order.getService();
            BigDecimal price = (svc != null && svc.getBasePrice() != null) ? svc.getBasePrice() : BigDecimal.ZERO;
            if (svc != null && order.getDepartment() != null) {
                Map<String, BigDecimal> deptPrices = parseDeptPrices(svc.getDepartmentPricesJson());
                if (deptPrices.containsKey(String.valueOf(order.getDepartment().getId()))) {
                    price = deptPrices.get(String.valueOf(order.getDepartment().getId()));
                }
            }
            order.setQuotedPrice(price);
            BigDecimal disc = order.getDiscountAmount() != null ? order.getDiscountAmount() : BigDecimal.ZERO;
            BigDecimal netDue = price.subtract(disc).max(BigDecimal.ZERO);
            order.setPaymentStatus(netDue.compareTo(BigDecimal.ZERO) == 0 ? "PAID" : "PENDING");
        }

        order = orderRepo.save(order);
        audit(tenantId, "ORDER", order.getId(), "ORDER_FULFILLMENT",
                "Fulfillment updated to " + nextFt
                        + (nextPartner != null ? (" (" + nextPartner + ")") : "")
                        + " · Quoted ₹" + order.getQuotedPrice());
        return mapOrder(order);
    }

    @Transactional
    public Map<String, Object> collectOrderPayment(Long orderId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        DiagnosticOrder order = orderRepo.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticOrder", "id", orderId));

        if (order.getStatus() == DiagnosticOrderStatus.CANCELLED) {
            throw new IllegalArgumentException("Cannot collect payment for a cancelled order.");
        }
        if ("EXTERNAL".equalsIgnoreCase(order.getFulfillmentType()) || "NOT_REQUIRED".equalsIgnoreCase(order.getPaymentStatus())) {
            throw new IllegalArgumentException("This test is marked as External (patient pays outside) and is not billed by the hospital.");
        }
        if ("PAID".equalsIgnoreCase(order.getPaymentStatus())) {
            throw new IllegalArgumentException("This diagnostic order is already paid (Invoice: " + order.getInvoiceNumber() + ").");
        }

        BigDecimal baseAmount = order.getQuotedPrice() != null ? order.getQuotedPrice() : BigDecimal.ZERO;
        BigDecimal existingDiscount = order.getDiscountAmount() != null ? order.getDiscountAmount() : BigDecimal.ZERO;
        BigDecimal existingPaid = order.getPaidAmount() != null ? order.getPaidAmount() : BigDecimal.ZERO;

        BigDecimal discount = existingDiscount;
        if (req.get("discount") != null && !String.valueOf(req.get("discount")).isBlank()) {
            discount = new BigDecimal(String.valueOf(req.get("discount")).trim());
            if (discount.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Discount cannot be negative.");
            }
            if (discount.compareTo(baseAmount) > 0) {
                throw new IllegalArgumentException("Discount cannot exceed order amount.");
            }
        }

        BigDecimal netDue = baseAmount.subtract(discount).max(BigDecimal.ZERO);
        BigDecimal remaining = netDue.subtract(existingPaid).max(BigDecimal.ZERO);

        BigDecimal collectNow = remaining;
        if (req.get("amount") != null && !String.valueOf(req.get("amount")).isBlank()) {
            collectNow = new BigDecimal(String.valueOf(req.get("amount")).trim());
            if (collectNow.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Payment amount cannot be negative.");
            }
        }
        if (netDue.compareTo(BigDecimal.ZERO) > 0 && collectNow.compareTo(BigDecimal.ZERO) == 0) {
            throw new IllegalArgumentException("Payment amount must be greater than zero.");
        }
        if (collectNow.compareTo(remaining) > 0) {
            collectNow = remaining;
        }

        String methodStr = clean(asStr(req.get("paymentMethod")));
        PaymentMethod method;
        try {
            method = methodStr != null ? PaymentMethod.valueOf(methodStr.toUpperCase()) : PaymentMethod.CASH;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid payment method. Allowed: CASH, CARD, UPI, NETBANKING, INSURANCE.");
        }

        String refNo = clean(asStr(req.get("referenceNumber")));
        String remarks = clean(asStr(req.get("remarks")));
        User actorUser = userRepo.findByEmail(currentActor()).orElse(null);

        BigDecimal newPaidTotal = existingPaid.add(collectNow);
        boolean fullyPaid = newPaidTotal.compareTo(netDue) >= 0;
        PaymentStatus invStatus = fullyPaid ? PaymentStatus.PAID : (newPaidTotal.compareTo(BigDecimal.ZERO) > 0 ? PaymentStatus.PARTIAL : PaymentStatus.PENDING);
        LocalDateTime now = LocalDateTime.now();
        String datePart = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String suffix = UUID.randomUUID().toString().substring(0, 4).toUpperCase();

        // Create or update standalone Billing invoice (appointment kept null to avoid 1:1 OPD invoice collision)
        Billing billing;
        BillingItem item;
        if (order.getBillingId() != null) {
            billing = billingRepo.findById(order.getBillingId()).orElse(null);
        } else {
            billing = null;
        }

        if (billing == null) {
            String invNo = "INV-DX-" + datePart + "-" + order.getId() + "-" + suffix;
            billing = Billing.builder()
                    .patient(order.getPatient())
                    .invoiceNumber(invNo)
                    .totalAmount(baseAmount)
                    .discount(discount)
                    .tax(BigDecimal.ZERO)
                    .insuranceAdjustment(BigDecimal.ZERO)
                    .netAmount(netDue)
                    .paidAmount(newPaidTotal)
                    .paymentStatus(invStatus)
                    .paymentMethod(method)
                    .paidAt(now)
                    .remarks("Diagnostic Order " + order.getOrderNumber() + (remarks != null ? " | " + remarks : ""))
                    .createdBy(actorUser)
                    .build();
            billing.setTenantId(tenantId);
            billing = billingRepo.save(billing);

            BillingItemType itemType = order.getDomain() == DiagnosticDomain.RADIOLOGY_IMAGING
                    ? BillingItemType.RADIOLOGY
                    : BillingItemType.PROCEDURE;
            item = BillingItem.builder()
                    .billing(billing)
                    .description(order.getService().getName() + " (" + order.getOrderNumber() + ")")
                    .amount(baseAmount)
                    .quantity(1)
                    .itemType(itemType)
                    .discount(discount)
                    .paidAmount(newPaidTotal)
                    .paymentStatus(invStatus)
                    .department(order.getDepartment())
                    .build();
            item = billingItemRepo.save(item);
        } else {
            billing.setDiscount(discount);
            billing.setNetAmount(netDue);
            billing.setPaidAmount(newPaidTotal);
            billing.setPaymentStatus(invStatus);
            billing.setPaymentMethod(method);
            billing.setPaidAt(now);
            if (remarks != null) {
                billing.setRemarks((billing.getRemarks() != null ? billing.getRemarks() + " | " : "") + remarks);
            }
            billing = billingRepo.save(billing);

            List<BillingItem> items = billingItemRepo.findByBillingId(billing.getId());
            item = items.isEmpty() ? null : items.get(0);
            if (item != null) {
                item.setDiscount(discount);
                item.setPaidAmount(newPaidTotal);
                item.setPaymentStatus(invStatus);
                item = billingItemRepo.save(item);
            }
        }

        String receiptNo = "RCP-DX-" + datePart + "-" + order.getId() + "-" + suffix;
        Payment payment = Payment.builder()
                .patient(order.getPatient())
                .billing(billing)
                .billingItem(item)
                .amount(collectNow)
                .method(method)
                .referenceNumber(refNo)
                .collectedById(actorUser != null ? actorUser.getId() : null)
                .receiptNumber(receiptNo)
                .build();
        payment.setTenantId(tenantId);
        paymentRepo.save(payment);

        order.setBillingId(billing.getId());
        order.setInvoiceNumber(billing.getInvoiceNumber());
        order.setReceiptNumber(receiptNo);
        order.setDiscountAmount(discount);
        order.setPaidAmount(newPaidTotal);
        order.setPaymentStatus(invStatus.name());
        order.setPaymentMethod(method.name());
        order.setPaymentReference(refNo);
        order.setPaidAt(now);
        order.setPaidBy(currentActor());
        order = orderRepo.save(order);

        audit(tenantId, "PAYMENT", order.getId(), "PAYMENT_COLLECT",
                String.format("Collected ₹%s (%s) for %s · Invoice: %s · Receipt: %s · Status: %s",
                        collectNow, method.name(), order.getOrderNumber(), billing.getInvoiceNumber(), receiptNo, invStatus.name()));

        return mapOrder(order);
    }

    // ─── Study Files (JPG, JPEG, PNG, PDF, DICOM) ────────────────────────────

    @Transactional
    public Map<String, Object> uploadStudyFile(Long orderId, MultipartFile file,
                                               String fileKind,
                                               String studyInstanceUid,
                                               String seriesInstanceUid,
                                               String sopInstanceUid,
                                               String modality,
                                               String seriesDescription,
                                               Integer instanceNumber) {
        Long tenantId = requireTenantId();
        DiagnosticOrder order = orderRepo.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticOrder", "id", orderId));

        if (order.getStatus() == DiagnosticOrderStatus.CANCELLED) {
            throw new IllegalArgumentException("Cannot upload files for a cancelled order.");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("File is empty.");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("File exceeds maximum allowed size of 25 MB.");
        }

        String safeOriginal = SecurityAccessHelper.sanitizeFilename(file.getOriginalFilename());
        String ext = "";
        int dot = safeOriginal.lastIndexOf('.');
        if (dot >= 0 && dot < safeOriginal.length() - 1) {
            ext = safeOriginal.substring(dot + 1).toLowerCase();
        }
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("Unsupported file type. Allowed: JPG, JPEG, PNG, PDF, DICOM (.dcm).");
        }

        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase() : "application/octet-stream";
        if (!ALLOWED_CONTENT_TYPES.contains(contentType) && !"dcm".equals(ext) && !"dicom".equals(ext)) {
            throw new IllegalArgumentException("Unsupported MIME type: " + contentType);
        }

        boolean isDicom = "dcm".equals(ext) || "dicom".equals(ext) || contentType.contains("dicom");
        String resolvedKind = clean(fileKind);
        if (resolvedKind == null) {
            if (isDicom) resolvedKind = "DICOM";
            else if ("pdf".equals(ext)) resolvedKind = "PDF_REPORT";
            else resolvedKind = "IMAGE";
        }

        String storedName = UUID.randomUUID().toString().substring(0, 8) + "_" + safeOriginal;
        Path baseDir = Paths.get("uploads", String.valueOf(tenantId), "diagnostics", String.valueOf(orderId)).normalize();
        Path targetPath = baseDir.resolve(storedName).normalize();
        if (!targetPath.startsWith(baseDir)) {
            throw new IllegalArgumentException("Invalid file path.");
        }

        try {
            Files.createDirectories(targetPath.getParent());
            Files.write(targetPath, file.getBytes());
        } catch (IOException e) {
            log.error("Failed to store diagnostic file: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to store diagnostic file.", e);
        }

        DiagnosticStudyFile studyFile = DiagnosticStudyFile.builder()
                .order(order)
                .patient(order.getPatient())
                .originalFileName(safeOriginal)
                .storageProvider("LOCAL")
                .storageKey(targetPath.toString().replace('\\', '/'))
                .mimeType(isDicom ? "application/dicom" : contentType)
                .fileKind(resolvedKind)
                .fileSize(file.getSize())
                .studyInstanceUid(clean(studyInstanceUid) != null ? clean(studyInstanceUid) : (isDicom ? ("STUDY-" + order.getId()) : null))
                .seriesInstanceUid(clean(seriesInstanceUid) != null ? clean(seriesInstanceUid) : (isDicom ? ("SERIES-" + order.getId() + "-1") : null))
                .sopInstanceUid(clean(sopInstanceUid) != null ? clean(sopInstanceUid) : (isDicom ? ("SOP-" + UUID.randomUUID().toString().substring(0, 12)) : null))
                .modality(clean(modality) != null ? clean(modality) : order.getService().getModality())
                .seriesDescription(clean(seriesDescription))
                .studyDate(LocalDate.now())
                .instanceNumber(instanceNumber)
                .uploadedBy(currentActor())
                .build();
        studyFile.setTenantId(tenantId);
        studyFile = fileRepo.save(studyFile);

        if (order.getStatus() == DiagnosticOrderStatus.ORDERED || order.getStatus() == DiagnosticOrderStatus.SCHEDULED || order.getStatus() == DiagnosticOrderStatus.IN_PROGRESS) {
            order.setStatus(DiagnosticOrderStatus.IMAGES_UPLOADED);
            orderRepo.save(order);
        }

        audit(tenantId, "FILE", studyFile.getId(), "FILE_UPLOAD",
                "Uploaded " + resolvedKind + " (" + safeOriginal + ") for order " + order.getOrderNumber());
        return mapFile(studyFile);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listOrderFiles(Long orderId) {
        Long tenantId = requireTenantId();
        orderRepo.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticOrder", "id", orderId));
        return fileRepo.findByOrderIdAndTenantIdOrderByUploadedAtDesc(orderId, tenantId).stream()
                .map(this::mapFile).toList();
    }

    @Transactional(readOnly = true)
    public DiagnosticStudyFile getFileEntity(Long fileId) {
        Long tenantId = requireTenantId();
        return fileRepo.findByIdAndTenantId(fileId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticStudyFile", "id", fileId));
    }

    @Transactional(readOnly = true)
    public Resource loadFileResource(DiagnosticStudyFile file) {
        try {
            Path p = Paths.get(file.getStorageKey()).normalize();
            Path allowedRoot = Paths.get("uploads", String.valueOf(file.getTenantId()), "diagnostics").normalize();
            if (!p.startsWith(allowedRoot)) {
                throw new IllegalArgumentException("Invalid file reference.");
            }
            Resource resource = new UrlResource(p.toUri());
            if (!resource.exists() || !resource.isReadable()) {
                throw new ResourceNotFoundException("DiagnosticStudyFile", "file", file.getOriginalFileName());
            }
            return resource;
        } catch (IOException e) {
            throw new RuntimeException("Failed to read diagnostic file.", e);
        }
    }

    @Transactional
    public void deleteFile(Long fileId) {
        Long tenantId = requireTenantId();
        DiagnosticStudyFile file = fileRepo.findByIdAndTenantId(fileId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticStudyFile", "id", fileId));
        try {
            Path p = Paths.get(file.getStorageKey()).normalize();
            Files.deleteIfExists(p);
        } catch (Exception e) {
            log.warn("Could not delete physical file {}: {}", file.getStorageKey(), e.getMessage());
        }
        DiagnosticOrder order = file.getOrder();
        fileRepo.delete(file);
        fileRepo.flush();

        // If the last file was deleted while the order was still in IMAGES_UPLOADED, revert status back to ORDERED
        if (order != null && order.getStatus() == DiagnosticOrderStatus.IMAGES_UPLOADED
                && fileRepo.countByOrderIdAndTenantId(order.getId(), tenantId) == 0) {
            order.setStatus(DiagnosticOrderStatus.ORDERED);
            orderRepo.save(order);
            audit(tenantId, "ORDER", order.getId(), "ORDER_STATUS",
                    "Status reverted to ORDERED because all uploaded files were deleted");
        }

        audit(tenantId, "FILE", fileId, "FILE_DELETE", "Deleted file " + file.getOriginalFileName());
    }

    // ─── Radiology & Diagnostic Reporting ────────────────────────────────────

    @Transactional
    public Map<String, Object> saveReport(Long orderId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        DiagnosticOrder order = orderRepo.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DiagnosticOrder", "id", orderId));
        if (order.getStatus() == DiagnosticOrderStatus.CANCELLED) {
            throw new IllegalArgumentException("Cannot save or finalize a report for a cancelled order.");
        }

        String status = clean(asStr(req.get("status")));
        if (status == null || !Set.of("DRAFT", "FINALIZED", "AMENDED").contains(status.toUpperCase())) {
            status = "DRAFT";
        } else {
            status = status.toUpperCase();
        }

        Optional<DiagnosticReport> latestOpt = reportRepo.findFirstByOrderIdAndTenantIdOrderByVersionDesc(orderId, tenantId);
        DiagnosticReport report;
        if ("AMENDED".equals(status) && latestOpt.isPresent()) {
            DiagnosticReport prev = latestOpt.get();
            report = DiagnosticReport.builder()
                    .order(order)
                    .version(prev.getVersion() + 1)
                    .status("AMENDED")
                    .amendmentReason(clean(asStr(req.get("amendmentReason"))))
                    .reportedBy(currentActor())
                    .finalizedBy(currentActor())
                    .finalizedAt(LocalDateTime.now())
                    .build();
        } else if (latestOpt.isPresent() && "DRAFT".equals(latestOpt.get().getStatus())) {
            report = latestOpt.get();
            report.setStatus(status);
        } else if (latestOpt.isPresent() && "FINALIZED".equals(status)) {
            report = latestOpt.get();
            report.setStatus("FINALIZED");
        } else {
            report = DiagnosticReport.builder()
                    .order(order)
                    .version(latestOpt.map(r -> r.getVersion() + 1).orElse(1))
                    .status(status)
                    .reportedBy(currentActor())
                    .build();
        }

        report.setTenantId(tenantId);
        report.setFindings(clean(asStr(req.get("findings"))));
        report.setImpression(clean(asStr(req.get("impression"))));
        report.setRecommendations(clean(asStr(req.get("recommendations"))));
        Long signedPdfFileId = asLong(req.get("signedPdfFileId"));
        if (signedPdfFileId != null) report.setSignedPdfFileId(signedPdfFileId);

        if ("FINALIZED".equals(status) || "AMENDED".equals(status)) {
            report.setFinalizedBy(currentActor());
            report.setFinalizedAt(LocalDateTime.now());
        }

        report = reportRepo.save(report);

        if ("DRAFT".equals(status)) {
            order.setStatus(DiagnosticOrderStatus.REPORT_DRAFT);
        } else if ("FINALIZED".equals(status)) {
            order.setStatus(DiagnosticOrderStatus.FINALIZED);
        } else if ("AMENDED".equals(status)) {
            order.setStatus(DiagnosticOrderStatus.AMENDED);
        }
        orderRepo.save(order);

        audit(tenantId, "REPORT", report.getId(), "REPORT_" + status,
                "Report v" + report.getVersion() + " " + status + " for order " + order.getOrderNumber());
        return mapReport(report);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listOrderReports(Long orderId) {
        Long tenantId = requireTenantId();
        return reportRepo.findByOrderIdAndTenantIdOrderByVersionDesc(orderId, tenantId).stream()
                .map(this::mapReport).toList();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listAuditLogs() {
        Long tenantId = requireTenantId();
        return auditRepo.findByTenantIdOrderByCreatedAtDesc(tenantId, PageRequest.of(0, 60)).stream()
                .map(l -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", l.getId());
                    m.put("entityType", l.getEntityType());
                    m.put("entityId", l.getEntityId());
                    m.put("action", l.getAction());
                    m.put("actorEmail", l.getActorEmail());
                    m.put("details", l.getDetails());
                    m.put("createdAt", l.getCreatedAt() != null ? l.getCreatedAt().toString() : "");
                    return m;
                }).toList();
    }

    // ─── Mappers ─────────────────────────────────────────────────────────────

    private Map<String, Object> mapCategory(DiagnosticCategory c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("domain", c.getDomain().name());
        m.put("code", c.getCode());
        m.put("name", c.getName());
        m.put("parentCategoryId", c.getParentCategory() != null ? c.getParentCategory().getId() : null);
        m.put("parentCategoryName", c.getParentCategory() != null ? c.getParentCategory().getName() : null);
        m.put("description", c.getDescription());
        m.put("displayOrder", c.getDisplayOrder());
        m.put("active", c.isActive());
        return m;
    }

    private Map<String, Object> mapService(DiagnosticService s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("domain", s.getDomain().name());
        m.put("categoryId", s.getCategory() != null ? s.getCategory().getId() : null);
        m.put("categoryCode", s.getCategory() != null ? s.getCategory().getCode() : null);
        m.put("categoryName", s.getCategory() != null ? s.getCategory().getName() : null);
        m.put("parentCategoryId", (s.getCategory() != null && s.getCategory().getParentCategory() != null) ? s.getCategory().getParentCategory().getId() : null);
        m.put("parentCategoryName", (s.getCategory() != null && s.getCategory().getParentCategory() != null) ? s.getCategory().getParentCategory().getName() : null);
        m.put("departmentId", s.getDepartment() != null ? s.getDepartment().getId() : null);
        m.put("departmentName", s.getDepartment() != null ? s.getDepartment().getName() : null);
        m.put("code", s.getCode());
        m.put("name", s.getName());
        m.put("modality", s.getModality());
        m.put("bodyPart", s.getBodyPart());
        m.put("description", s.getDescription());
        m.put("basePrice", s.getBasePrice());
        m.put("departmentPrices", parseDeptPrices(s.getDepartmentPricesJson()));
        m.put("requiresDicom", s.isRequiresDicom());
        m.put("fulfillmentType", s.getFulfillmentType() != null ? s.getFulfillmentType() : "IN_HOUSE");
        m.put("partnerLabName", s.getPartnerLabName());
        m.put("turnaroundTime", s.getTurnaroundTime());
        m.put("sampleInstructions", s.getSampleInstructions());
        m.put("preparationInstructions", s.getPreparationInstructions());
        m.put("active", s.isActive());
        m.put("updatedAt", s.getUpdatedAt() != null ? s.getUpdatedAt().toString() : null);
        return m;
    }

    private Map<String, Object> mapOrder(DiagnosticOrder o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.getId());
        m.put("orderNumber", o.getOrderNumber());
        m.put("domain", o.getDomain().name());
        m.put("patientId", o.getPatient().getId());
        m.put("patientName", (o.getPatient().getFirstName() + " " + (o.getPatient().getLastName() != null ? o.getPatient().getLastName() : "")).trim());
        m.put("patientCode", o.getPatient().getPatientCode());
        m.put("appointmentId", o.getAppointment() != null ? o.getAppointment().getId() : null);
        m.put("ipdAdmissionId", o.getIpdAdmission() != null ? o.getIpdAdmission().getId() : null);
        m.put("admissionNumber", o.getIpdAdmission() != null ? o.getIpdAdmission().getAdmissionNumber() : null);
        m.put("consultationId", o.getConsultationId());
        m.put("supplementary", Boolean.TRUE.equals(o.getSupplementary()));
        m.put("supplementaryReason", o.getSupplementaryReason());
        m.put("doctorId", o.getDoctor() != null ? o.getDoctor().getId() : null);
        m.put("doctorName", o.getDoctor() != null && o.getDoctor().getUser() != null ? o.getDoctor().getUser().getFullName() : null);
        m.put("serviceId", o.getService().getId());
        m.put("serviceCode", o.getService().getCode());
        m.put("serviceName", o.getService().getName());
        m.put("modality", o.getService().getModality());
        m.put("categoryName", o.getService().getCategory() != null ? o.getService().getCategory().getName() : null);
        m.put("requiresDicom", o.getService().isRequiresDicom());
        m.put("departmentName", o.getDepartment() != null ? o.getDepartment().getName() : null);
        m.put("status", o.getStatus().name());
        m.put("priority", o.getPriority());
        m.put("clinicalIndication", o.getClinicalIndication());
        m.put("quotedPrice", o.getQuotedPrice());
        m.put("discountAmount", o.getDiscountAmount() != null ? o.getDiscountAmount() : BigDecimal.ZERO);
        m.put("paidAmount", o.getPaidAmount() != null ? o.getPaidAmount() : BigDecimal.ZERO);
        m.put("paymentStatus", o.getPaymentStatus());
        m.put("fulfillmentType", o.getFulfillmentType() != null ? o.getFulfillmentType() : "IN_HOUSE");
        m.put("partnerLabName", o.getPartnerLabName());
        m.put("billingId", o.getBillingId());
        m.put("invoiceNumber", o.getInvoiceNumber());
        m.put("receiptNumber", o.getReceiptNumber());
        m.put("paymentMethod", o.getPaymentMethod());
        m.put("paymentReference", o.getPaymentReference());
        m.put("paidAt", o.getPaidAt() != null ? o.getPaidAt().toString() : null);
        m.put("paidBy", o.getPaidBy());
        m.put("cancellationReason", o.getCancellationReason());
        m.put("orderedBy", o.getOrderedBy());
        m.put("orderedAt", o.getOrderedAt() != null ? o.getOrderedAt().toString() : null);

        List<DiagnosticStudyFile> files = fileRepo.findByOrderIdAndTenantIdOrderByUploadedAtDesc(o.getId(), o.getTenantId());
        m.put("fileCount", files.size());
        reportRepo.findFirstByOrderIdAndTenantIdOrderByVersionDesc(o.getId(), o.getTenantId())
                .ifPresent(r -> m.put("latestReport", mapReport(r)));
        return m;
    }

    private Map<String, Object> mapFile(DiagnosticStudyFile f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.getId());
        m.put("orderId", f.getOrder().getId());
        m.put("originalFileName", f.getOriginalFileName());
        m.put("storageProvider", f.getStorageProvider());
        m.put("mimeType", f.getMimeType());
        m.put("fileKind", f.getFileKind());
        m.put("fileSize", f.getFileSize());
        m.put("studyInstanceUid", f.getStudyInstanceUid());
        m.put("seriesInstanceUid", f.getSeriesInstanceUid());
        m.put("sopInstanceUid", f.getSopInstanceUid());
        m.put("modality", f.getModality());
        m.put("seriesDescription", f.getSeriesDescription());
        m.put("studyDate", f.getStudyDate() != null ? f.getStudyDate().toString() : null);
        m.put("instanceNumber", f.getInstanceNumber());
        m.put("uploadedBy", f.getUploadedBy());
        m.put("uploadedAt", f.getUploadedAt() != null ? f.getUploadedAt().toString() : null);
        return m;
    }

    private Map<String, Object> mapReport(DiagnosticReport r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("orderId", r.getOrder().getId());
        m.put("version", r.getVersion());
        m.put("status", r.getStatus());
        m.put("findings", r.getFindings());
        m.put("impression", r.getImpression());
        m.put("recommendations", r.getRecommendations());
        m.put("signedPdfFileId", r.getSignedPdfFileId());
        m.put("reportedBy", r.getReportedBy());
        m.put("finalizedBy", r.getFinalizedBy());
        m.put("finalizedAt", r.getFinalizedAt() != null ? r.getFinalizedAt().toString() : null);
        m.put("amendmentReason", r.getAmendmentReason());
        m.put("updatedAt", r.getUpdatedAt() != null ? r.getUpdatedAt().toString() : null);
        return m;
    }

    private String asStr(Object v) { return v == null ? null : String.valueOf(v); }
    private Long asLong(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try { return Long.parseLong(String.valueOf(v).trim()); } catch (Exception e) { return null; }
    }
    private Integer asInt(Object v, int def) {
        if (v == null || String.valueOf(v).isBlank()) return def;
        try { return Integer.parseInt(String.valueOf(v).trim()); } catch (Exception e) { return def; }
    }
}
