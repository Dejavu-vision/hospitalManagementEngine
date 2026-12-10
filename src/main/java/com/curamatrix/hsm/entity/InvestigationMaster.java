package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "investigation_masters", uniqueConstraints = {
    @UniqueConstraint(name = "uk_inv_master_code", columnNames = {"code"})
}, indexes = {
    @Index(name = "idx_inv_master_status_cat", columnList = "status, category_id"),
    @Index(name = "idx_inv_master_type", columnList = "investigation_type, status")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationMaster {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, length = 60)
    private String code;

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

    @Column(name = "default_turnaround_time", length = 80)
    private String defaultTurnaroundTime;

    @Column(name = "fasting_required", nullable = false)
    @Builder.Default
    private boolean fastingRequired = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private MasterInvestigationStatus status = MasterInvestigationStatus.DRAFT;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "cloned_from_id")
    private Long clonedFromId;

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
