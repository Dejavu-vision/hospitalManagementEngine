package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "template_source_documents", indexes = {
    @Index(name = "idx_tpl_src_doc_tenant", columnList = "tenant_id, created_at"),
    @Index(name = "idx_tpl_src_doc_hash", columnList = "sha256_hash")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TemplateSourceDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NULL = Super Admin central master upload; non-null = Hospital-isolated upload */
    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(name = "uploaded_by_user_id")
    private Long uploadedByUserId;

    @Column(name = "uploaded_by_name", length = 150)
    private String uploadedByName;

    @Column(name = "original_file_name", nullable = false, length = 255)
    private String originalFileName;

    @Column(name = "content_type", nullable = false, length = 150)
    private String contentType;

    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    @Column(name = "storage_path", nullable = false, length = 500)
    private String storagePath;

    @Column(name = "sha256_hash", length = 80)
    private String sha256Hash;

    @Column(name = "extracted_raw_text", columnDefinition = "TEXT")
    private String extractedRawText;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
