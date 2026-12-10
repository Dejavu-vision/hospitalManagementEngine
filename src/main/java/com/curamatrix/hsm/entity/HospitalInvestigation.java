package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.InvestigationType;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "hospital_investigations", uniqueConstraints = {
    @UniqueConstraint(name = "uk_hosp_inv_code_tenant", columnNames = {"local_code", "tenant_id"})
}, indexes = {
    @Index(name = "idx_hosp_inv_tenant_enabled", columnList = "tenant_id, is_enabled, is_active"),
    @Index(name = "idx_hosp_inv_master_tenant", columnList = "master_investigation_id, tenant_id"),
    @Index(name = "idx_hosp_inv_labsvc", columnList = "lab_service_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HospitalInvestigation extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_investigation_id")
    private InvestigationMaster masterInvestigation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_department_id")
    private HospitalLabDepartment labDepartment;

    /** Optional 1:1 bridge to existing LabService so Billing & Prescriptions work seamlessly */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_service_id")
    private LabService labService;

    @Column(name = "local_code", nullable = false, length = 60)
    private String localCode;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    private LabCategory category;

    @Column(name = "subcategory", length = 120)
    private String subcategory;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "investigation_type", nullable = false, length = 30)
    @Builder.Default
    private InvestigationType investigationType = InvestigationType.SINGLE;

    @Column(name = "sample_type", length = 150)
    private String sampleType;

    @Column(name = "tube_name", length = 120)
    private String tubeName;

    @Column(name = "tube_color", length = 30)
    private String tubeColor;

    @Column(name = "specimen_requirements", columnDefinition = "TEXT")
    private String specimenRequirements;

    @Column(name = "collection_instructions", columnDefinition = "TEXT")
    private String collectionInstructions;

    @Column(name = "processing_methodology", length = 200)
    private String processingMethodology;

    @Column(name = "turnaround_time", length = 80)
    private String turnaroundTime;

    @Column(name = "fasting_required", nullable = false)
    @Builder.Default
    private boolean fastingRequired = false;

    @Column(name = "reporting_preferences_json", columnDefinition = "TEXT")
    private String reportingPreferencesJson;

    @Column(name = "is_custom", nullable = false)
    @Builder.Default
    private boolean isCustom = false;

    @Column(name = "is_enabled", nullable = false)
    @Builder.Default
    private boolean enabled = true;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "adopted_master_version")
    private Long adoptedMasterVersion;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "updated_by_user_id")
    private Long updatedByUserId;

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
