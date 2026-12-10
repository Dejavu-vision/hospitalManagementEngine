package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "investigation_panels", indexes = {
    @Index(name = "idx_inv_panel_tenant", columnList = "tenant_id, is_active"),
    @Index(name = "idx_inv_panel_master", columnList = "master_investigation_id"),
    @Index(name = "idx_inv_panel_hosp", columnList = "hospital_investigation_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationPanel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** NULL for global master panels; non-null for hospital panels */
    @Column(name = "tenant_id")
    private Long tenantId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_investigation_id")
    private InvestigationMaster masterInvestigation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_investigation_id")
    private HospitalInvestigation hospitalInvestigation;

    @Column(name = "code", nullable = false, length = 60)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "allow_individual_order", nullable = false)
    @Builder.Default
    private boolean allowIndividualOrder = true;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @OneToMany(mappedBy = "panel", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("displayOrder ASC")
    @Builder.Default
    private List<PanelItem> items = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
