package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "doctor_medicine_presets", indexes = {
    @Index(name = "idx_doc_med_preset_tenant_doc", columnList = "tenant_id, doctor_id"),
    @Index(name = "idx_doc_med_preset_doc_med", columnList = "tenant_id, doctor_id, medicine_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DoctorMedicinePreset extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "doctor_id", nullable = false)
    private Long doctorId;

    /**
     * Optional link to the hospital's medicines catalogue entry.
     * Null when the doctor saved a personal custom medicine.
     */
    @Column(name = "medicine_id")
    private Long medicineId;

    @Column(name = "medicine_name", nullable = false, length = 250)
    private String medicineName;

    @Column(name = "medicine_strength", length = 100)
    private String medicineStrength;

    @Column(name = "medicine_form", length = 60)
    @Builder.Default
    private String medicineForm = "TABLET";

    @Column(name = "dose_am")
    private Double am;

    @Column(name = "dose_noon")
    private Double noon;

    @Column(name = "dose_pm")
    private Double pm;

    /**
     * Food/administration relation: AF, BF, WF, Local, Inhalation, Parenteral, or empty.
     */
    @Column(name = "timing", length = 30)
    private String timing;

    @Column(name = "duration_days")
    private Integer durationDays;

    @Column(name = "sos")
    @Builder.Default
    private Boolean sos = false;

    @Column(name = "instructions", columnDefinition = "TEXT")
    private String instructions;

    @Column(name = "pinned")
    @Builder.Default
    private Boolean pinned = true;

    @Column(name = "sort_order")
    @Builder.Default
    private Integer sortOrder = 0;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
