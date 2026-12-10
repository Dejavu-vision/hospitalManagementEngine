package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.TemplateVersionStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "template_versions", uniqueConstraints = {
    @UniqueConstraint(name = "uk_tpl_version_num", columnNames = {"template_id", "version_number"})
}, indexes = {
    @Index(name = "idx_tpl_ver_status", columnList = "template_id, status")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TemplateVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_id", nullable = false)
    private InvestigationTemplate template;

    @Column(name = "version_number", nullable = false)
    private Integer versionNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private TemplateVersionStatus status = TemplateVersionStatus.DRAFT;

    @Column(name = "effective_date")
    private LocalDate effectiveDate;

    @Column(name = "change_description", length = 500)
    private String changeDescription;

    @Column(name = "header_notes", columnDefinition = "TEXT")
    private String headerNotes;

    @Column(name = "footer_notes", columnDefinition = "TEXT")
    private String footerNotes;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_by_name", length = 150)
    private String createdByName;

    @Column(name = "submitted_by_user_id")
    private Long submittedByUserId;

    @Column(name = "submitted_by_name", length = 150)
    private String submittedByName;

    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @Column(name = "approved_by_user_id")
    private Long approvedByUserId;

    @Column(name = "approved_by_name", length = 150)
    private String approvedByName;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "source_document_id")
    private Long sourceDocumentId;

    @Column(name = "ai_generation_request_id")
    private Long aiGenerationRequestId;

    @Column(name = "immutable_locked", nullable = false)
    @Builder.Default
    private boolean immutableLocked = false;

    @OneToMany(mappedBy = "templateVersion", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("displayOrder ASC")
    @Builder.Default
    private List<TemplateParameter> parameters = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Version
    @ColumnDefault("0")
    @Builder.Default
    private Long version = 0L;
}
