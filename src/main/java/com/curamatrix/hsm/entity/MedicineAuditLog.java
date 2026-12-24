package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "medicine_audit_logs", indexes = {
    @Index(name = "idx_med_audit_tenant_created", columnList = "tenant_id, created_at")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MedicineAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(name = "medicine_id")
    private Long medicineId;

    @Column(name = "medicine_name", length = 250)
    private String medicineName;

    @Column(nullable = false, length = 40)
    private String action; // CREATE, UPDATE, ACTIVATE, DEACTIVATE, IMPORT

    @Column(name = "actor_email", length = 150)
    private String actorEmail;

    @Column(columnDefinition = "TEXT")
    private String details;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
