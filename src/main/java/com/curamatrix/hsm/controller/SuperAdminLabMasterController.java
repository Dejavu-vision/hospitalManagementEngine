package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.InvestigationMaster;
import com.curamatrix.hsm.entity.InvestigationParameter;
import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.InvestigationMasterRepository;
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
@RequestMapping("/api/super-admin/lab-master")
@RequiredArgsConstructor
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class SuperAdminLabMasterController {

    private final LabMasterService masterService;
    private final InvestigationTemplateService templateService;
    private final InvestigationPanelService panelService;
    private final InvestigationMasterRepository masterRepository;
    private final LabAuditService auditService;

    @GetMapping
    public ResponseEntity<Page<InvestigationMasterDto>> listMasters(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) InvestigationType type,
            @RequestParam(required = false) MasterInvestigationStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.ASC, "name"));
        return ResponseEntity.ok(masterService.listMasters(q, categoryId, type, status, pageable));
    }

    @GetMapping("/{id}")
    public ResponseEntity<InvestigationMasterDto> getMaster(@PathVariable Long id) {
        return ResponseEntity.ok(masterService.getMaster(id));
    }

    @PostMapping
    public ResponseEntity<InvestigationMasterDto> createMaster(@Valid @RequestBody InvestigationMasterDto req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(masterService.saveMaster(null, req));
    }

    @PutMapping("/{id}")
    public ResponseEntity<InvestigationMasterDto> updateMaster(@PathVariable Long id,
                                                             @Valid @RequestBody InvestigationMasterDto req) {
        return ResponseEntity.ok(masterService.saveMaster(id, req));
    }

    @PostMapping("/{id}/duplicate")
    public ResponseEntity<InvestigationMasterDto> duplicateMaster(@PathVariable Long id,
                                                                @RequestBody(required = false) Map<String, String> body) {
        String code = body != null ? body.get("code") : null;
        String name = body != null ? body.get("name") : null;
        return ResponseEntity.status(HttpStatus.CREATED).body(masterService.duplicateMaster(id, code, name));
    }

    @PatchMapping("/{id}/publish")
    public ResponseEntity<InvestigationMasterDto> publishMaster(@PathVariable Long id) {
        return ResponseEntity.ok(masterService.publishMaster(id));
    }

    @PatchMapping("/{id}/archive")
    public ResponseEntity<InvestigationMasterDto> archiveMaster(@PathVariable Long id) {
        return ResponseEntity.ok(masterService.archiveMaster(id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteMaster(@PathVariable Long id) {
        masterService.deleteMaster(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/usage")
    public ResponseEntity<List<Map<String, Object>>> getMasterUsage(@PathVariable Long id) {
        return ResponseEntity.ok(masterService.getHospitalUsage(id));
    }

    // ── Master Panel Composition ────────────────────────────────────────────

    @GetMapping("/{id}/panel")
    public ResponseEntity<InvestigationPanelDto> getPanel(@PathVariable Long id) {
        return ResponseEntity.ok(panelService.getMasterPanel(id));
    }

    @PutMapping("/{id}/panel")
    public ResponseEntity<InvestigationPanelDto> savePanel(@PathVariable Long id,
                                                           @RequestBody InvestigationPanelDto req) {
        return ResponseEntity.ok(panelService.saveMasterPanel(id, req));
    }

    // ── Master Template Builder & Versioning ────────────────────────────────

    @GetMapping("/{id}/template")
    public ResponseEntity<InvestigationTemplateDto> getTemplate(@PathVariable Long id) {
        return ResponseEntity.ok(templateService.getTemplateForMaster(id));
    }

    @PostMapping("/{id}/template/draft")
    public ResponseEntity<TemplateVersionDto> saveTemplateDraft(@PathVariable Long id,
                                                                @RequestBody TemplateVersionDto req) {
        InvestigationMaster master = masterRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", id));
        return ResponseEntity.ok(templateService.saveDraftForOwner(null, master, null, req));
    }

    @PostMapping("/template-versions/{versionId}/clone")
    public ResponseEntity<TemplateVersionDto> cloneVersionToDraft(@PathVariable Long versionId,
                                                                    @RequestBody(required = false) Map<String, String> body) {
        String desc = body != null ? body.get("changeDescription") : null;
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(templateService.createDraftFromVersion(versionId, null, desc));
    }

    @PostMapping("/template-versions/{versionId}/submit-review")
    public ResponseEntity<TemplateVersionDto> submitForReview(@PathVariable Long versionId,
                                                                @RequestBody(required = false) Map<String, String> body) {
        String comments = body != null ? body.get("comments") : null;
        return ResponseEntity.ok(templateService.submitForReview(versionId, null, comments));
    }

    @PostMapping("/template-versions/{versionId}/approve")
    public ResponseEntity<TemplateVersionDto> approveVersion(@PathVariable Long versionId,
                                                               @RequestBody(required = false) Map<String, Object> body) {
        String comments = body != null && body.get("comments") != null ? String.valueOf(body.get("comments")) : null;
        boolean verifyRanges = body != null && Boolean.TRUE.equals(body.get("verifyRanges"));
        return ResponseEntity.ok(templateService.approveVersion(versionId, null, verifyRanges, comments));
    }

    @PostMapping("/template-versions/{versionId}/publish")
    public ResponseEntity<TemplateVersionDto> publishVersion(@PathVariable Long versionId,
                                                             @RequestBody(required = false) Map<String, String> body) {
        String comments = body != null ? body.get("comments") : null;
        return ResponseEntity.ok(templateService.publishVersion(versionId, null, comments));
    }

    @GetMapping("/template-versions/{versionId}")
    public ResponseEntity<TemplateVersionDto> getVersionDetail(@PathVariable Long versionId) {
        return ResponseEntity.ok(templateService.getVersionDetail(versionId, null, true));
    }

    // ── Global Parameter Library & Audit Logs ───────────────────────────────

    @GetMapping("/parameters")
    public ResponseEntity<List<InvestigationParameter>> listGlobalParameters() {
        return ResponseEntity.ok(masterService.listGlobalParameters());
    }

    @PostMapping("/parameters")
    public ResponseEntity<InvestigationParameter> createGlobalParameter(@RequestBody InvestigationParameter req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(masterService.saveGlobalParameter(null, req));
    }

    @GetMapping("/audit-logs")
    public ResponseEntity<Page<InvestigationAuditLogDto>> getAuditLogs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size) {
        return ResponseEntity.ok(auditService.getLogs(null, null, null, PageRequest.of(page, Math.min(size, 100))));
    }
}
