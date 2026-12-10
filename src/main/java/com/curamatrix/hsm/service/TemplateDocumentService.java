package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.AiTemplateDtos.TemplateSourceDocumentDto;
import com.curamatrix.hsm.entity.TemplateSourceDocument;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.TemplateSourceDocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class TemplateDocumentService {

    private static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "pdf", "png", "jpg", "jpeg", "webp", "docx", "txt", "csv", "tsv", "md", "json", "html", "htm"
    );

    private final TemplateSourceDocumentRepository documentRepository;
    private final TemplateDocumentExtractor extractor;
    private final LabAuditService auditService;

    @Transactional
    public TemplateSourceDocumentDto uploadDocument(Long tenantId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded document file is empty.");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("Document exceeds maximum allowed size of 10MB.");
        }

        String rawName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "document.txt";
        String cleanName = Paths.get(rawName).getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_");
        String ext = cleanName.contains(".")
                ? cleanName.substring(cleanName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)
                : "";
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("Unsupported format. Allowed: PDF, PNG, JPG, WEBP, DOCX, TXT, CSV, JSON, HTML.");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new RuntimeException("Failed to read uploaded file", e);
        }

        String scopeFolder = tenantId != null ? String.valueOf(tenantId) : "master";
        String uniqueFileName = UUID.randomUUID().toString().substring(0, 8) + "_" + cleanName;
        String relPath = String.format("uploads/%s/template-sources/%s", scopeFolder, uniqueFileName);
        Path target = Paths.get(relPath);

        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            throw new RuntimeException("Failed to store template reference document", e);
        }

        String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
        String extractedText = extractor.extractText(cleanName, contentType, bytes);
        User actor = auditService.resolveCurrentUser();

        TemplateSourceDocument entity = TemplateSourceDocument.builder()
                .tenantId(tenantId)
                .uploadedByUserId(actor != null ? actor.getId() : null)
                .uploadedByName(actor != null ? actor.getFullName() : "System")
                .originalFileName(cleanName)
                .contentType(contentType)
                .fileSize(file.getSize())
                .storagePath(relPath)
                .sha256Hash(sha256Hex(bytes))
                .extractedRawText(extractedText)
                .build();

        entity = documentRepository.save(entity);
        auditService.record(tenantId, "TemplateSourceDocument", entity.getId(), "UPLOAD",
                "Uploaded template reference document " + cleanName, null, null);
        return toDto(entity, tenantId == null);
    }

    @Transactional(readOnly = true)
    public TemplateSourceDocument getOwnedDocument(Long documentId, Long tenantId) {
        if (tenantId == null) {
            return documentRepository.findByIdAndTenantIdIsNull(documentId)
                    .orElseThrow(() -> new ResourceNotFoundException("TemplateSourceDocument", "id", documentId));
        }
        return documentRepository.findByIdAndTenantId(documentId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateSourceDocument", "id", documentId));
    }

    @Transactional(readOnly = true)
    public Resource loadAsResource(Long documentId, Long tenantId) {
        TemplateSourceDocument doc = getOwnedDocument(documentId, tenantId);
        try {
            Path p = Paths.get(doc.getStoragePath());
            Resource res = new UrlResource(p.toUri());
            if (!res.exists() || !res.isReadable()) {
                throw new ResourceNotFoundException("TemplateSourceDocument", "file", doc.getOriginalFileName());
            }
            return res;
        } catch (IOException e) {
            throw new RuntimeException("Unable to read template source document", e);
        }
    }

    @Transactional(readOnly = true)
    public List<TemplateSourceDocumentDto> listRecent(Long tenantId) {
        List<TemplateSourceDocument> list = tenantId == null
                ? documentRepository.findTop20ByTenantIdIsNullOrderByCreatedAtDesc()
                : documentRepository.findTop20ByTenantIdOrderByCreatedAtDesc(tenantId);
        return list.stream().map(d -> toDto(d, tenantId == null)).toList();
    }

    public TemplateSourceDocumentDto toDto(TemplateSourceDocument d, boolean isMaster) {
        String downloadPrefix = isMaster
                ? "/api/super-admin/lab-master/ai/documents/"
                : "/api/lab-config/ai/documents/";
        return TemplateSourceDocumentDto.builder()
                .id(d.getId())
                .tenantId(d.getTenantId())
                .originalFileName(d.getOriginalFileName())
                .contentType(d.getContentType())
                .fileSize(d.getFileSize())
                .uploadedByName(d.getUploadedByName())
                .extractedRawText(d.getExtractedRawText())
                .downloadUrl(downloadPrefix + d.getId() + "/download")
                .createdAt(d.getCreatedAt())
                .build();
    }

    private String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
