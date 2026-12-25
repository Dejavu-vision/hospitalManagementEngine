package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.LabBillingResponsibility;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "external_lab_partners", uniqueConstraints = {
        @UniqueConstraint(name = "uk_ext_lab_code_tenant", columnNames = {"code", "tenant_id"})
}, indexes = {
        @Index(name = "idx_ext_lab_tenant_active", columnList = "tenant_id, is_active")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExternalLabPartner extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, length = 40)
    private String code;

    @Column(name = "name", nullable = false, length = 150)
    private String name;

    @Column(name = "contact_person", length = 120)
    private String contactPerson;

    @Column(name = "phone", length = 40)
    private String phone;

    @Column(name = "email", length = 150)
    private String email;

    @Column(name = "address", columnDefinition = "TEXT")
    private String address;

    @Column(name = "accreditation", length = 100)
    private String accreditation;

    @Column(name = "portal_url", length = 255)
    private String portalUrl;

    @Column(name = "default_tat_hours")
    private Integer defaultTatHours;

    @Enumerated(EnumType.STRING)
    @Column(name = "default_billing_responsibility", length = 30, nullable = false)
    @Builder.Default
    private LabBillingResponsibility defaultBillingResponsibility = LabBillingResponsibility.HOSPITAL_COLLECTS;

    @Column(name = "payment_terms_days")
    @Builder.Default
    private Integer paymentTermsDays = 30;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
