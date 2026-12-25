package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "medicines", indexes = {
    @Index(name = "idx_medicine_tenant_active", columnList = "tenant_id, is_active"),
    @Index(name = "idx_medicine_name", columnList = "name")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Medicine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(name = "generic_name", length = 200)
    private String genericName;

    @Column(length = 200)
    private String brand;

    @Column(columnDefinition = "TEXT")
    private String composition;

    /**
     * Comma-separated approved clinical/dictation aliases (configured by hospital admin).
     */
    @Column(name = "aliases", columnDefinition = "TEXT")
    private String aliases;

    @Column(length = 100)
    private String strength;

    @Column(length = 60)
    private String form;

    @Column(length = 100)
    private String category;

    @Column(length = 200)
    private String manufacturer;

    /**
     * Hospital/tenant owner. Null represents legacy shared catalog entries
     * visible across tenants; all newly added/imported medicines are scoped per tenant.
     */
    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    @Builder.Default
    @Column(name = "is_insurance_payable")
    private Boolean isInsurancePayable = true;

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
