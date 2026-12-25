package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.LabBillingResponsibility;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "external_lab_test_mappings", uniqueConstraints = {
        @UniqueConstraint(name = "uk_ext_lab_test_map_tenant", columnNames = {"external_lab_partner_id", "lab_service_id", "tenant_id"})
}, indexes = {
        @Index(name = "idx_ext_lab_map_service", columnList = "tenant_id, lab_service_id, is_active"),
        @Index(name = "idx_ext_lab_map_partner", columnList = "tenant_id, external_lab_partner_id, is_active")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExternalLabTestMapping extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "external_lab_partner_id", nullable = false)
    private ExternalLabPartner partner;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_service_id", nullable = false)
    private LabService labService;

    @Column(name = "vendor_test_code", length = 60)
    private String vendorTestCode;

    @Column(name = "vendor_test_name", length = 200)
    private String vendorTestName;

    @Column(name = "purchase_price", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal purchasePrice = BigDecimal.ZERO;

    @Column(name = "patient_price", precision = 12, scale = 2)
    private BigDecimal patientPrice;

    @Column(name = "tat_hours")
    private Integer tatHours;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_responsibility", length = 30, nullable = false)
    @Builder.Default
    private LabBillingResponsibility billingResponsibility = LabBillingResponsibility.HOSPITAL_COLLECTS;

    @Column(name = "sample_type", length = 120)
    private String sampleType;

    @Column(name = "is_primary", nullable = false)
    @Builder.Default
    private boolean primary = false;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
