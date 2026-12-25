package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.entity.ExternalLabPartner;
import com.curamatrix.hsm.entity.ExternalLabTestMapping;
import com.curamatrix.hsm.entity.LabService;
import com.curamatrix.hsm.enums.LabBillingResponsibility;
import com.curamatrix.hsm.enums.LabTestAvailability;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.ExternalLabPartnerRepository;
import com.curamatrix.hsm.repository.ExternalLabTestMappingRepository;
import com.curamatrix.hsm.repository.LabServiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class ExternalLabPartnerService {

    private final ExternalLabPartnerRepository partnerRepository;
    private final ExternalLabTestMappingRepository mappingRepository;
    private final LabServiceRepository labServiceRepository;
    private final LabAuditService labAuditService;

    // ─── Partner CRUD ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listPartners(boolean activeOnly) {
        Long tenantId = requireTenantId();
        List<ExternalLabPartner> list = activeOnly
                ? partnerRepository.findByTenantIdAndActiveTrueOrderByNameAsc(tenantId)
                : partnerRepository.findByTenantIdOrderByNameAsc(tenantId);
        return list.stream().map(this::mapPartner).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getPartner(Long id) {
        Long tenantId = requireTenantId();
        ExternalLabPartner p = partnerRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", id));
        return mapPartner(p);
    }

    @Transactional
    public Map<String, Object> savePartner(Long id, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        String name = reqStr(req, "name", "Partner lab name is required.");
        String code = clean(asStr(req.get("code")));
        if (code == null) {
            String base = name.toUpperCase().replaceAll("[^A-Z0-9]", "");
            code = "EXT-" + base.substring(0, Math.min(8, Math.max(1, base.length())))
                    + "-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        } else {
            code = code.toUpperCase();
        }

        ExternalLabPartner partner;
        Map<String, Object> before = null;
        boolean isNew = (id == null);
        if (isNew) {
            if (partnerRepository.existsByCodeAndTenantId(code, tenantId)) {
                throw new DuplicateResourceException("ExternalLabPartner", "code", code);
            }
            partner = ExternalLabPartner.builder().code(code).name(name).build();
            partner.setTenantId(tenantId);
        } else {
            partner = partnerRepository.findByIdAndTenantId(id, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", id));
            before = mapPartner(partner);
            if (!partner.getCode().equalsIgnoreCase(code) && partnerRepository.existsByCodeAndTenantId(code, tenantId)) {
                throw new DuplicateResourceException("ExternalLabPartner", "code", code);
            }
            partner.setCode(code);
            partner.setName(name);
        }

        partner.setContactPerson(clean(asStr(req.get("contactPerson"))));
        partner.setPhone(clean(asStr(req.get("phone"))));
        partner.setEmail(clean(asStr(req.get("email"))));
        partner.setAddress(clean(asStr(req.get("address"))));
        partner.setAccreditation(clean(asStr(req.get("accreditation"))));
        partner.setPortalUrl(clean(asStr(req.get("portalUrl"))));
        partner.setDefaultTatHours(asInt(req.get("defaultTatHours")));
        partner.setPaymentTermsDays(asInt(req.get("paymentTermsDays")) != null ? asInt(req.get("paymentTermsDays")) : 30);
        partner.setNotes(clean(asStr(req.get("notes"))));

        String respStr = clean(asStr(req.get("defaultBillingResponsibility")));
        if (respStr != null) {
            partner.setDefaultBillingResponsibility(LabBillingResponsibility.valueOf(respStr.toUpperCase()));
        } else if (partner.getDefaultBillingResponsibility() == null) {
            partner.setDefaultBillingResponsibility(LabBillingResponsibility.HOSPITAL_COLLECTS);
        }

        if (req.containsKey("active") && req.get("active") != null) {
            partner.setActive(Boolean.parseBoolean(String.valueOf(req.get("active"))));
        }

        partner = partnerRepository.save(partner);
        Map<String, Object> after = mapPartner(partner);
        labAuditService.record(tenantId, "LAB_PARTNER", partner.getId(),
                isNew ? "PARTNER_CREATE" : "PARTNER_UPDATE",
                (isNew ? "Registered external lab: " : "Updated external lab: ") + partner.getName(),
                before, after);
        return after;
    }

    @Transactional
    public Map<String, Object> setPartnerActive(Long id, boolean active) {
        Long tenantId = requireTenantId();
        ExternalLabPartner partner = partnerRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", id));
        Map<String, Object> before = mapPartner(partner);
        partner.setActive(active);
        partner = partnerRepository.save(partner);
        Map<String, Object> after = mapPartner(partner);
        labAuditService.record(tenantId, "LAB_PARTNER", partner.getId(),
                active ? "PARTNER_ACTIVATE" : "PARTNER_DEACTIVATE",
                (active ? "Activated" : "Deactivated") + " external lab: " + partner.getName(),
                before, after);
        return after;
    }

    // ─── Test Mappings ────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listMappingsByPartner(Long partnerId) {
        Long tenantId = requireTenantId();
        partnerRepository.findByIdAndTenantId(partnerId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", partnerId));
        return mappingRepository.findByTenantIdAndPartnerIdOrderByIdDesc(tenantId, partnerId)
                .stream().map(this::mapMapping).toList();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listMappingsByService(Long labServiceId) {
        Long tenantId = requireTenantId();
        return mappingRepository.findByTenantIdAndLabServiceIdAndActiveTrueOrderByPrimaryDescIdAsc(tenantId, labServiceId)
                .stream().map(this::mapMapping).toList();
    }

    @Transactional
    public Map<String, Object> saveMapping(Long partnerId, Long mappingId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        ExternalLabPartner partner = partnerRepository.findByIdAndTenantId(partnerId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", partnerId));

        Long labServiceId = asLong(req.get("labServiceId"));
        if (labServiceId == null && mappingId == null) {
            throw new IllegalArgumentException("labServiceId is required.");
        }

        ExternalLabTestMapping mapping;
        Map<String, Object> before = null;
        boolean isNew = (mappingId == null);
        LabService labService;

        if (isNew) {
            labService = labServiceRepository.findByIdAndTenantId(labServiceId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("LabService", "id", labServiceId));
            Optional<ExternalLabTestMapping> existing = mappingRepository
                    .findByTenantIdAndPartnerIdAndLabServiceId(tenantId, partnerId, labServiceId);
            if (existing.isPresent()) {
                mapping = existing.get();
                before = mapMapping(mapping);
                isNew = false;
            } else {
                mapping = ExternalLabTestMapping.builder()
                        .partner(partner)
                        .labService(labService)
                        .build();
                mapping.setTenantId(tenantId);
            }
        } else {
            mapping = mappingRepository.findByIdAndTenantId(mappingId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("ExternalLabTestMapping", "id", mappingId));
            before = mapMapping(mapping);
            labService = mapping.getLabService();
        }

        mapping.setVendorTestCode(clean(asStr(req.get("vendorTestCode"))));
        mapping.setVendorTestName(clean(asStr(req.get("vendorTestName"))));
        mapping.setSampleType(clean(asStr(req.get("sampleType"))));
        mapping.setNotes(clean(asStr(req.get("notes"))));

        BigDecimal purchasePrice = asBigDecimal(req.get("purchasePrice"));
        if (purchasePrice != null) {
            if (purchasePrice.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("Purchase price cannot be negative.");
            }
            mapping.setPurchasePrice(purchasePrice);
        } else if (mapping.getPurchasePrice() == null) {
            mapping.setPurchasePrice(BigDecimal.ZERO);
        }

        BigDecimal patientPrice = asBigDecimal(req.get("patientPrice"));
        if (patientPrice != null && patientPrice.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Patient price cannot be negative.");
        }
        mapping.setPatientPrice(patientPrice);

        Integer tat = asInt(req.get("tatHours"));
        if (tat != null && tat < 0) {
            throw new IllegalArgumentException("Turnaround time cannot be negative.");
        }
        mapping.setTatHours(tat != null ? tat : partner.getDefaultTatHours());

        String respStr = clean(asStr(req.get("billingResponsibility")));
        mapping.setBillingResponsibility(respStr != null
                ? LabBillingResponsibility.valueOf(respStr.toUpperCase())
                : partner.getDefaultBillingResponsibility());

        boolean markPrimary = req.containsKey("primary") && Boolean.parseBoolean(String.valueOf(req.get("primary")));
        boolean markActive = !req.containsKey("active") || req.get("active") == null || Boolean.parseBoolean(String.valueOf(req.get("active")));
        mapping.setActive(markActive);

        if (markPrimary && markActive) {
            List<ExternalLabTestMapping> siblings = mappingRepository
                    .findByTenantIdAndLabServiceIdAndActiveTrueOrderByPrimaryDescIdAsc(tenantId, labService.getId());
            for (ExternalLabTestMapping s : siblings) {
                if (mapping.getId() == null || !s.getId().equals(mapping.getId())) {
                    if (s.isPrimary()) {
                        s.setPrimary(false);
                        mappingRepository.save(s);
                    }
                }
            }
            mapping.setPrimary(true);
        } else if (req.containsKey("primary")) {
            mapping.setPrimary(false);
        }

        mapping = mappingRepository.save(mapping);

        // Keep LabService default routing synced when marked primary
        if (mapping.isPrimary() && mapping.isActive()) {
            labService.setDefaultPartnerId(partner.getId());
            labService.setPartnerLabName(partner.getName());
            labService.setDefaultPurchasePrice(mapping.getPurchasePrice());
            labService.setDefaultTurnaroundHours(mapping.getTatHours());
            labService.setDefaultBillingResponsibility(mapping.getBillingResponsibility());
            if (Boolean.parseBoolean(String.valueOf(req.get("setServiceOutsourced")))) {
                labService.setAvailability(LabTestAvailability.OUTSOURCED);
                labService.setFulfillmentType("OUTSOURCED");
                labService.setUnavailableReason(null);
            }
            labServiceRepository.save(labService);
        }

        Map<String, Object> after = mapMapping(mapping);
        labAuditService.record(tenantId, "LAB_PARTNER_MAPPING", mapping.getId(),
                isNew ? "MAPPING_CREATE" : "MAPPING_UPDATE",
                "Mapped " + labService.getServiceName() + " → " + partner.getName()
                        + " (Buy ₹" + mapping.getPurchasePrice()
                        + (mapping.getPatientPrice() != null ? ", Sell ₹" + mapping.getPatientPrice() : "") + ")",
                before, after);
        return after;
    }

    @Transactional
    public void deleteMapping(Long mappingId) {
        Long tenantId = requireTenantId();
        ExternalLabTestMapping mapping = mappingRepository.findByIdAndTenantId(mappingId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ExternalLabTestMapping", "id", mappingId));
        Map<String, Object> before = mapMapping(mapping);
        LabService svc = mapping.getLabService();
        boolean wasPrimary = mapping.isPrimary();
        mappingRepository.delete(mapping);
        if (wasPrimary && svc.getDefaultPartnerId() != null && svc.getDefaultPartnerId().equals(mapping.getPartner().getId())) {
            List<ExternalLabTestMapping> remaining = mappingRepository
                    .findByTenantIdAndLabServiceIdAndActiveTrueOrderByPrimaryDescIdAsc(tenantId, svc.getId());
            if (!remaining.isEmpty()) {
                ExternalLabTestMapping next = remaining.get(0);
                next.setPrimary(true);
                mappingRepository.save(next);
                svc.setDefaultPartnerId(next.getPartner().getId());
                svc.setPartnerLabName(next.getPartner().getName());
            } else {
                svc.setDefaultPartnerId(null);
                svc.setPartnerLabName(null);
            }
            labServiceRepository.save(svc);
        }
        labAuditService.record(tenantId, "LAB_PARTNER_MAPPING", mappingId,
                "MAPPING_DELETE", "Removed partner mapping for " + svc.getServiceName(), before, null);
    }

    @Transactional
    public Map<String, Object> updateServiceAvailability(Long labServiceId, Map<String, Object> req) {
        Long tenantId = requireTenantId();
        LabService svc = labServiceRepository.findByIdAndTenantId(labServiceId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("LabService", "id", labServiceId));
        Map<String, Object> before = mapServiceRouting(svc);

        String avStr = reqStr(req, "availability", "availability is required.");
        LabTestAvailability av = LabTestAvailability.valueOf(avStr.toUpperCase());
        svc.setAvailability(av);

        if (av == LabTestAvailability.IN_HOUSE) {
            svc.setFulfillmentType("IN_HOUSE");
            svc.setUnavailableReason(null);
        } else if (av == LabTestAvailability.OUTSOURCED) {
            svc.setFulfillmentType("OUTSOURCED");
            svc.setUnavailableReason(null);
        } else {
            svc.setUnavailableReason(clean(asStr(req.get("unavailableReason"))));
        }

        Long defaultPartnerId = asLong(req.get("defaultPartnerId"));
        if (defaultPartnerId != null) {
            ExternalLabPartner partner = partnerRepository.findByIdAndTenantId(defaultPartnerId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("ExternalLabPartner", "id", defaultPartnerId));
            svc.setDefaultPartnerId(partner.getId());
            svc.setPartnerLabName(partner.getName());
            if (svc.getDefaultTurnaroundHours() == null && partner.getDefaultTatHours() != null) {
                svc.setDefaultTurnaroundHours(partner.getDefaultTatHours());
            }
        } else if (req.containsKey("defaultPartnerId") && req.get("defaultPartnerId") == null) {
            svc.setDefaultPartnerId(null);
            svc.setPartnerLabName(null);
        }

        if (req.containsKey("defaultTurnaroundHours")) {
            svc.setDefaultTurnaroundHours(asInt(req.get("defaultTurnaroundHours")));
        }
        if (req.containsKey("defaultPurchasePrice")) {
            svc.setDefaultPurchasePrice(asBigDecimal(req.get("defaultPurchasePrice")));
        }
        if (req.containsKey("defaultBillingResponsibility")) {
            String br = clean(asStr(req.get("defaultBillingResponsibility")));
            svc.setDefaultBillingResponsibility(br != null ? LabBillingResponsibility.valueOf(br.toUpperCase()) : null);
        }

        svc = labServiceRepository.save(svc);
        Map<String, Object> after = mapServiceRouting(svc);
        labAuditService.record(tenantId, "LAB_SERVICE_ROUTING", svc.getId(),
                "AVAILABILITY_UPDATE",
                svc.getServiceName() + " set to " + av.name()
                        + (svc.getPartnerLabName() != null ? " (" + svc.getPartnerLabName() + ")" : ""),
                before, after);
        return after;
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private Map<String, Object> mapPartner(ExternalLabPartner p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("code", p.getCode());
        m.put("name", p.getName());
        m.put("contactPerson", p.getContactPerson());
        m.put("phone", p.getPhone());
        m.put("email", p.getEmail());
        m.put("address", p.getAddress());
        m.put("accreditation", p.getAccreditation());
        m.put("portalUrl", p.getPortalUrl());
        m.put("defaultTatHours", p.getDefaultTatHours());
        m.put("defaultBillingResponsibility", p.getDefaultBillingResponsibility() != null
                ? p.getDefaultBillingResponsibility().name() : LabBillingResponsibility.HOSPITAL_COLLECTS.name());
        m.put("paymentTermsDays", p.getPaymentTermsDays());
        m.put("notes", p.getNotes());
        m.put("active", p.isActive());
        m.put("createdAt", p.getCreatedAt());
        m.put("updatedAt", p.getUpdatedAt());
        return m;
    }

    private Map<String, Object> mapMapping(ExternalLabTestMapping map) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", map.getId());
        m.put("partnerId", map.getPartner().getId());
        m.put("partnerName", map.getPartner().getName());
        m.put("labServiceId", map.getLabService().getId());
        m.put("serviceName", map.getLabService().getServiceName());
        m.put("serviceCode", map.getLabService().getServiceCode());
        m.put("category", map.getLabService().getCategory() != null ? map.getLabService().getCategory().name() : null);
        m.put("catalogPrice", map.getLabService().getDefaultPrice());
        m.put("vendorTestCode", map.getVendorTestCode());
        m.put("vendorTestName", map.getVendorTestName());
        m.put("purchasePrice", map.getPurchasePrice());
        m.put("patientPrice", map.getPatientPrice());
        m.put("tatHours", map.getTatHours());
        m.put("billingResponsibility", map.getBillingResponsibility() != null
                ? map.getBillingResponsibility().name() : LabBillingResponsibility.HOSPITAL_COLLECTS.name());
        m.put("sampleType", map.getSampleType());
        m.put("primary", map.isPrimary());
        m.put("active", map.isActive());
        m.put("notes", map.getNotes());
        return m;
    }

    private Map<String, Object> mapServiceRouting(LabService s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("serviceName", s.getServiceName());
        m.put("serviceCode", s.getServiceCode());
        m.put("availability", s.getAvailability() != null ? s.getAvailability().name() : "IN_HOUSE");
        m.put("fulfillmentType", s.getFulfillmentType());
        m.put("defaultPartnerId", s.getDefaultPartnerId());
        m.put("partnerLabName", s.getPartnerLabName());
        m.put("defaultTurnaroundHours", s.getDefaultTurnaroundHours());
        m.put("defaultPurchasePrice", s.getDefaultPurchasePrice());
        m.put("defaultBillingResponsibility", s.getDefaultBillingResponsibility() != null ? s.getDefaultBillingResponsibility().name() : null);
        m.put("unavailableReason", s.getUnavailableReason());
        return m;
    }

    private Long requireTenantId() {
        Long t = TenantContext.getTenantId();
        if (t == null) throw new IllegalStateException("Tenant context is missing.");
        return t;
    }

    private String reqStr(Map<String, Object> req, String key, String msg) {
        String v = clean(asStr(req.get(key)));
        if (v == null) throw new IllegalArgumentException(msg);
        return v;
    }

    private String asStr(Object o) { return o == null ? null : String.valueOf(o); }
    private String clean(String s) { return (s == null || s.trim().isEmpty()) ? null : s.trim(); }
    private Long asLong(Object o) {
        String s = clean(asStr(o));
        return s == null ? null : Long.parseLong(s);
    }
    private Integer asInt(Object o) {
        String s = clean(asStr(o));
        return s == null ? null : Integer.parseInt(s);
    }
    private BigDecimal asBigDecimal(Object o) {
        String s = clean(asStr(o));
        return s == null ? null : new BigDecimal(s);
    }
}
