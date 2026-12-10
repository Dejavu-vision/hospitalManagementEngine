package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.lab.AiTemplateDtos.*;
import com.curamatrix.hsm.entity.TemplateSourceDocument;
import com.curamatrix.hsm.service.AiTemplateGenerationService;
import com.curamatrix.hsm.service.LabAuditService;
import com.curamatrix.hsm.service.PlatformAiKeyService;
import com.curamatrix.hsm.service.TemplateDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class AiTemplateController {

    private final AiTemplateGenerationService aiService;
    private final TemplateDocumentService documentService;
    private final PlatformAiKeyService aiKeyService;
    private final LabAuditService auditService;

    // ── Super Admin Platform AI Configuration (DB-persisted, no restart needed) ─

    @GetMapping("/api/super-admin/ai-settings")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<PlatformAiKeyService.AiSettingsStatus> getAiSettings() {
        return ResponseEntity.ok(aiKeyService.getStatus());
    }

    @PutMapping("/api/super-admin/ai-settings")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<PlatformAiKeyService.AiSettingsStatus> updateAiSettings(
            @RequestBody java.util.Map<String, Object> body) {
        var actor = auditService.resolveCurrentUser();
        String updatedBy = actor != null ? actor.getFullName() : "Super Admin";
        String provider = body.get("provider") != null ? String.valueOf(body.get("provider")) : null;
        String geminiApiKey = body.get("geminiApiKey") != null ? String.valueOf(body.get("geminiApiKey")) : null;
        String geminiModel = body.get("geminiModel") != null ? String.valueOf(body.get("geminiModel")) : null;
        String openaiApiKey = body.get("openaiApiKey") != null ? String.valueOf(body.get("openaiApiKey")) : null;
        String openaiModel = body.get("openaiModel") != null ? String.valueOf(body.get("openaiModel")) : null;
        boolean clearGemini = Boolean.TRUE.equals(body.get("clearGeminiKey"));
        boolean clearOpenai = Boolean.TRUE.equals(body.get("clearOpenaiKey"));
        return ResponseEntity.ok(aiKeyService.updateSettings(
                provider, geminiApiKey, geminiModel, openaiApiKey, openaiModel, clearGemini, clearOpenai, updatedBy
        ));
    }

    // ── Super Admin Central Master AI Endpoints ──────────────────────────────

    @PostMapping(value = "/api/super-admin/lab-master/ai/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<TemplateSourceDocumentDto> uploadMasterDocument(@RequestParam("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED).body(documentService.uploadDocument(null, file));
    }

    @GetMapping("/api/super-admin/lab-master/ai/documents")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<List<TemplateSourceDocumentDto>> listMasterDocuments() {
        return ResponseEntity.ok(documentService.listRecent(null));
    }

    @GetMapping("/api/super-admin/lab-master/ai/documents/{docId}/download")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<Resource> downloadMasterDocument(@PathVariable Long docId) {
        return serveDocument(docId, null);
    }

    @PostMapping("/api/super-admin/lab-master/ai/generate")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<AiTemplateGenerationResponse> generateMaster(@RequestBody AiTemplateGenerateRequest req) {
        req.setTargetScope("MASTER");
        return ResponseEntity.ok(aiService.generateOrExtract(null, req));
    }

    @PostMapping("/api/super-admin/lab-master/ai/onboard-investigation")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<AiInvestigationOnboardingResponse> onboardMaster(@RequestBody AiInvestigationOnboardingRequest req) {
        req.setTargetScope("MASTER");
        return ResponseEntity.ok(aiService.onboardInvestigation(null, req));
    }

    @PostMapping("/api/super-admin/lab-master/ai/retry/{requestId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<AiTemplateGenerationResponse> retryMaster(
            @PathVariable Long requestId,
            @RequestParam(defaultValue = "true") boolean saveAsDraft) {
        return ResponseEntity.ok(aiService.retryGeneration(null, requestId, saveAsDraft));
    }

    @PostMapping("/api/super-admin/lab-master/ai/refine")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<AiTemplateRefineResponse> refineMaster(@RequestBody AiTemplateRefineRequest req) {
        req.setTargetScope("MASTER");
        return ResponseEntity.ok(aiService.refineDraft(null, req));
    }

    @GetMapping("/api/super-admin/lab-master/ai/history")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<List<AiTemplateGenerationResponse>> masterHistory(
            @RequestParam(required = false) Long targetInvestigationId) {
        return ResponseEntity.ok(aiService.listHistory(null, "MASTER", targetInvestigationId));
    }

    // ── Hospital-Scoped AI Endpoints ─────────────────────────────────────────

    @PostMapping(value = "/api/lab-config/ai/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<TemplateSourceDocumentDto> uploadHospitalDocument(@RequestParam("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(documentService.uploadDocument(TenantContext.getTenantId(), file));
    }

    @GetMapping("/api/lab-config/ai/documents")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<List<TemplateSourceDocumentDto>> listHospitalDocuments() {
        return ResponseEntity.ok(documentService.listRecent(TenantContext.getTenantId()));
    }

    @GetMapping("/api/lab-config/ai/documents/{docId}/download")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<Resource> downloadHospitalDocument(@PathVariable Long docId) {
        return serveDocument(docId, TenantContext.getTenantId());
    }

    @PostMapping("/api/lab-config/ai/generate")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<AiTemplateGenerationResponse> generateHospital(@RequestBody AiTemplateGenerateRequest req) {
        req.setTargetScope("HOSPITAL");
        return ResponseEntity.ok(aiService.generateOrExtract(TenantContext.getTenantId(), req));
    }

    @PostMapping("/api/lab-config/ai/onboard-investigation")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<AiInvestigationOnboardingResponse> onboardHospital(@RequestBody AiInvestigationOnboardingRequest req) {
        req.setTargetScope("HOSPITAL");
        return ResponseEntity.ok(aiService.onboardInvestigation(TenantContext.getTenantId(), req));
    }

    @PostMapping("/api/lab-config/ai/retry/{requestId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<AiTemplateGenerationResponse> retryHospital(
            @PathVariable Long requestId,
            @RequestParam(defaultValue = "true") boolean saveAsDraft) {
        return ResponseEntity.ok(aiService.retryGeneration(TenantContext.getTenantId(), requestId, saveAsDraft));
    }

    @PostMapping("/api/lab-config/ai/refine")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<AiTemplateRefineResponse> refineHospital(@RequestBody AiTemplateRefineRequest req) {
        req.setTargetScope("HOSPITAL");
        return ResponseEntity.ok(aiService.refineDraft(TenantContext.getTenantId(), req));
    }

    @GetMapping("/api/lab-config/ai/history")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<List<AiTemplateGenerationResponse>> hospitalHistory(
            @RequestParam(required = false) Long targetInvestigationId) {
        return ResponseEntity.ok(aiService.listHistory(TenantContext.getTenantId(), "HOSPITAL", targetInvestigationId));
    }

    private ResponseEntity<Resource> serveDocument(Long docId, Long tenantId) {
        TemplateSourceDocument meta = documentService.getOwnedDocument(docId, tenantId);
        Resource res = documentService.loadAsResource(docId, tenantId);
        MediaType mt = MediaType.APPLICATION_OCTET_STREAM;
        try {
            if (meta.getContentType() != null) mt = MediaType.parseMediaType(meta.getContentType());
        } catch (Exception ignored) {}
        return ResponseEntity.ok()
                .contentType(mt)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + meta.getOriginalFileName() + "\"")
                .body(res);
    }
}
