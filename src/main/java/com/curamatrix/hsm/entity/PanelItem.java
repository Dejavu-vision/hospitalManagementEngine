package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "panel_items", indexes = {
    @Index(name = "idx_panel_item_panel", columnList = "panel_id, display_order")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PanelItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "panel_id", nullable = false)
    private InvestigationPanel panel;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "child_master_id")
    private InvestigationMaster childMasterInvestigation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "child_hospital_investigation_id")
    private HospitalInvestigation childHospitalInvestigation;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;

    @Column(name = "mandatory_in_panel", nullable = false)
    @Builder.Default
    private boolean mandatoryInPanel = true;

    @Column(name = "independently_orderable", nullable = false)
    @Builder.Default
    private boolean independentlyOrderable = true;
}
