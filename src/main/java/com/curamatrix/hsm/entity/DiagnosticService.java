package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.DiagnosticDomain;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "diagnostic_services", uniqueConstraints = {
    @UniqueConstraint(name = "uk_diag_svc_code_tenant", columnNames = {"code", "tenant_id"})
}, indexes = {
    @Index(name = "idx_diag_svc_tenant_domain", columnList = "tenant_id, domain, is_active")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DiagnosticService extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private DiagnosticDomain domain;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    private DiagnosticCategory category;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    @Column(nullable = false, length = 60)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(length = 60)
    private String modality; // XRAY, MRI, CT, USG, DOPPLER, MAMMOGRAPHY, DEXA, FLUOROSCOPY, PET, ECG, ECHO, TMT, HOLTER, EEG, EMG, NCV, PFT, SPIROMETRY, OTHER

    @Column(name = "body_part", length = 120)
    private String bodyPart;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "base_price", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal basePrice = BigDecimal.ZERO;

    /** JSON map of departmentId -> custom BigDecimal price for department-wise pricing */
    @Column(name = "department_prices_json", columnDefinition = "TEXT")
    private String departmentPricesJson;

    @Column(name = "requires_dicom", nullable = false)
    @Builder.Default
    private boolean requiresDicom = false;

    @Column(name = "fulfillment_type", length = 20)
    @Builder.Default
    private String fulfillmentType = "IN_HOUSE"; // IN_HOUSE, OUTSOURCED, EXTERNAL

    @Column(name = "partner_lab_name", length = 150)
    private String partnerLabName;

    @Column(name = "turnaround_time", length = 80)
    private String turnaroundTime;

    @Column(name = "sample_instructions", columnDefinition = "TEXT")
    private String sampleInstructions;

    @Column(name = "preparation_instructions", columnDefinition = "TEXT")
    private String preparationInstructions;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "created_by", length = 150)
    private String createdBy;

    @Column(name = "updated_by", length = 150)
    private String updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
