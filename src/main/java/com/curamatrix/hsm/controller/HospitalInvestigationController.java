package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.HospitalInvestigation;
import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.HospitalInvestigationRepository;
import com.curamatrix.hsm.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/lab-config")
@RequiredArgsConstructor
public class HospitalInvestigationController {

    private final HospitalInvestigationService hospitalInvService;
    private final HospitalLabDepartmentService departmentService;
    private final InvestigationTemplateService templateService;
    private final InvestigationPanelService panelService;
    private final HospitalInvestigationRepository hospInvRepository;
    private final LabAuditService auditService;

    // ── Central Master Discovery & Adoption ─────────────────────────────────

    @GetMapping("/central-catalogue")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<Page<InvestigationMasterDto>> discoverCentralCatalogue(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) InvestigationType type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.ASC, "name"));
        return ResponseEntity.ok(hospitalInvService.discoverCentralCatalogue(q, categoryId, type, pageable));
    }

    @PostMapping("/adopt/{masterId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalInvestigationDto> adoptMasterInvestigation(
            @PathVariable Long masterId,
            @RequestBody(required = false) AdoptMasterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(hospitalInvService.adoptFromMaster(masterId, request));
    }

    // ── Hospital Investigations CRUD ────────────────────────────────────────

    @GetMapping("/investigations")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<Page<HospitalInvestigationDto>> listInvestigations(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) InvestigationType type,
            @RequestParam(defaultValue = "false") boolean enabledOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 1000), Sort.by(Sort.Direction.ASC, "name"));
        return ResponseEntity.ok(hospitalInvService.listHospitalInvestigations(q, categoryId, type, enabledOnly, pageable));
    }

    @GetMapping("/investigations/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<HospitalInvestigationDto> getInvestigation(@PathVariable Long id) {
        return ResponseEntity.ok(hospitalInvService.getById(id));
    }

    @GetMapping("/investigations/by-lab-service/{labServiceId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<HospitalInvestigationDto> getByLabServiceId(@PathVariable Long labServiceId) {
        return ResponseEntity.ok(hospitalInvService.getByLabServiceId(labServiceId));
    }

    @PostMapping("/investigations")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalInvestigationDto> createInvestigation(
            @Valid @RequestBody HospitalInvestigationDto req) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(hospitalInvService.saveHospitalInvestigation(null, req));
    }

    @PutMapping("/investigations/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalInvestigationDto> updateInvestigation(
            @PathVariable Long id,
            @Valid @RequestBody HospitalInvestigationDto req) {
        return ResponseEntity.ok(hospitalInvService.saveHospitalInvestigation(id, req));
    }

    @PostMapping("/investigations/{id}/duplicate")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalInvestigationDto> duplicateInvestigation(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(hospitalInvService.duplicateHospitalInvestigation(id));
    }

    @PatchMapping("/investigations/{id}/enabled")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalInvestigationDto> toggleEnabled(
            @PathVariable Long id,
            @RequestParam boolean enabled) {
        return ResponseEntity.ok(hospitalInvService.toggleEnabled(id, enabled));
    }

    @DeleteMapping("/investigations/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Void> archiveInvestigation(@PathVariable Long id) {
        hospitalInvService.deleteHospitalInvestigation(id);
        return ResponseEntity.noContent().build();
    }

    // ── Hospital Panel Composition ──────────────────────────────────────────

    @GetMapping("/investigations/{id}/panel")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<InvestigationPanelDto> getPanel(@PathVariable Long id) {
        return ResponseEntity.ok(panelService.getHospitalPanel(id, TenantContext.getTenantId()));
    }

    @PutMapping("/investigations/{id}/panel")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<InvestigationPanelDto> savePanel(@PathVariable Long id,
                                                           @RequestBody InvestigationPanelDto req) {
        return ResponseEntity.ok(panelService.saveHospitalPanel(id, TenantContext.getTenantId(), req));
    }

    // ── Hospital Template Builder & Versions ────────────────────────────────

    @GetMapping("/investigations/{id}/template")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<InvestigationTemplateDto> getTemplate(@PathVariable Long id) {
        return ResponseEntity.ok(templateService.getTemplateForHospital(id, TenantContext.getTenantId()));
    }

    @PostMapping("/investigations/{id}/template/draft")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<TemplateVersionDto> saveTemplateDraft(@PathVariable Long id,
                                                                @RequestBody TemplateVersionDto req) {
        Long tenantId = TenantContext.getTenantId();
        HospitalInvestigation hi = hospInvRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", id));
        return ResponseEntity.ok(templateService.saveDraftForOwner(tenantId, null, hi, req));
    }

    @PostMapping("/template-versions/{versionId}/clone")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<TemplateVersionDto> cloneVersionToDraft(@PathVariable Long versionId,
                                                                    @RequestBody(required = false) Map<String, String> body) {
        String desc = body != null ? body.get("changeDescription") : null;
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(templateService.createDraftFromVersion(versionId, TenantContext.getTenantId(), desc));
    }

    @PostMapping("/template-versions/{versionId}/submit-review")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<TemplateVersionDto> submitForReview(@PathVariable Long versionId,
                                                              @RequestBody(required = false) Map<String, String> body) {
        String comments = body != null ? body.get("comments") : null;
        return ResponseEntity.ok(templateService.submitForReview(versionId, TenantContext.getTenantId(), comments));
    }

    @PostMapping("/template-versions/{versionId}/approve")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TemplateVersionDto> approveVersion(@PathVariable Long versionId,
                                                             @RequestBody(required = false) Map<String, Object> body) {
        String comments = body != null && body.get("comments") != null ? String.valueOf(body.get("comments")) : null;
        boolean verifyRanges = body != null && Boolean.TRUE.equals(body.get("verifyRanges"));
        return ResponseEntity.ok(templateService.approveVersion(versionId, TenantContext.getTenantId(), verifyRanges, comments));
    }

    @PostMapping("/template-versions/{versionId}/publish")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TemplateVersionDto> publishVersion(@PathVariable Long versionId,
                                                             @RequestBody(required = false) Map<String, String> body) {
        String comments = body != null ? body.get("comments") : null;
        return ResponseEntity.ok(templateService.publishVersion(versionId, TenantContext.getTenantId(), comments));
    }

    @GetMapping("/template-versions/{versionId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<TemplateVersionDto> getVersionDetail(@PathVariable Long versionId) {
        return ResponseEntity.ok(templateService.getVersionDetail(versionId, TenantContext.getTenantId(), true));
    }

    // ── Reference Ranges & Context Evaluator ────────────────────────────────

    @GetMapping("/investigations/{id}/ranges")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR')")
    public ResponseEntity<List<ReferenceRangeDto>> listRanges(@PathVariable Long id) {
        return ResponseEntity.ok(templateService.listHospitalRanges(TenantContext.getTenantId(), id));
    }

    @PostMapping("/investigations/{id}/ranges")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<ReferenceRangeDto> createRange(@PathVariable Long id,
                                                         @RequestBody ReferenceRangeDto req) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(templateService.saveHospitalRange(TenantContext.getTenantId(), id, null, req));
    }

    @PutMapping("/investigations/{id}/ranges/{rangeId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<ReferenceRangeDto> updateRange(@PathVariable Long id,
                                                         @PathVariable Long rangeId,
                                                         @RequestBody ReferenceRangeDto req) {
        return ResponseEntity.ok(templateService.saveHospitalRange(TenantContext.getTenantId(), id, rangeId, req));
    }

    @GetMapping("/evaluate-range")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<ResolvedRangeResponse> evaluateRange(
            @RequestParam Long templateParameterId,
            @RequestParam(required = false) Long hospitalInvestigationId,
            @RequestParam(required = false) Gender gender,
            @RequestParam(required = false) Integer ageDays,
            @RequestParam(required = false) String methodName,
            @RequestParam(required = false) String value) {
        return ResponseEntity.ok(templateService.evaluateForContext(
                templateParameterId, hospitalInvestigationId, TenantContext.getTenantId(),
                gender, ageDays, methodName, value));
    }

    // ── Hospital Lab Departments ────────────────────────────────────────────

    @GetMapping("/departments")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<List<HospitalLabDepartmentDto>> listDepartments(
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        return ResponseEntity.ok(departmentService.list(activeOnly));
    }

    @PostMapping("/departments")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalLabDepartmentDto> createDepartment(@Valid @RequestBody HospitalLabDepartmentDto req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(departmentService.save(null, req));
    }

    @PutMapping("/departments/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<HospitalLabDepartmentDto> updateDepartment(@PathVariable Long id,
                                                                     @Valid @RequestBody HospitalLabDepartmentDto req) {
        return ResponseEntity.ok(departmentService.save(id, req));
    }

    // ── Audit Trail ─────────────────────────────────────────────────────────

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<Page<InvestigationAuditLogDto>> getAuditLogs(
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) Long entityId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size) {
        return ResponseEntity.ok(auditService.getLogs(
                TenantContext.getTenantId(), entityType, entityId, PageRequest.of(page, Math.min(size, 100))));
    }
}
