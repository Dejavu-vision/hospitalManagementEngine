package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.TemplateType;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "investigation_templates", indexes = {
    @Index(name = "idx_inv_tpl_master", columnList = "master_investigation_id"),
    @Index(name = "idx_inv_tpl_hosp", columnList = "hospital_investigation_id"),
    @Index(name = "idx_inv_tpl_tenant_active", columnList = "tenant_id, is_active")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationTemplate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NULL for central master templates; non-null for hospital-owned templates */
    @Column(name = "tenant_id")
    private Long tenantId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_investigation_id")
    private InvestigationMaster masterInvestigation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_investigation_id")
    private HospitalInvestigation hospitalInvestigation;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "template_type", nullable = false, length = 40)
    @Builder.Default
    private TemplateType templateType = TemplateType.MULTI_PARAMETER;

    @Column(name = "active_version_number")
    private Integer activeVersionNumber;

    @Column(name = "active_published_version_id")
    private Long activePublishedVersionId;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @OneToMany(mappedBy = "template", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("versionNumber DESC")
    @Builder.Default
    private List<TemplateVersion> versions = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
