package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "doctor_medicine_presets", indexes = {
    @Index(name = "idx_doc_med_preset_tenant_doc", columnList = "tenant_id, doctor_id"),
    @Index(name = "idx_doc_med_preset_doc_med", columnList = "tenant_id, doctor_id, medicine_id"),
    @Index(name = "idx_doc_med_preset_tenant_type", columnList = "tenant_id, item_type, visibility")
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
     * Quick Pick item type: MEDICINE, EXERCISE, YOUTUBE_VIDEO, PATIENT_INSTRUCTION,
     * FOLLOWUP_CARE_PLAN, or CUSTOM. Null legacy rows are treated as MEDICINE.
     */
    @Column(name = "item_type", length = 40)
    @Builder.Default
    private String itemType = "MEDICINE";

    /** Optional doctor/hospital category (e.g. Cardiology, Physiotherapy, Post-Op). */
    @Column(name = "category", length = 100)
    private String category;

    /** Visibility scope: PRIVATE (creator only) or HOSPITAL (shared across tenant). */
    @Column(name = "visibility", length = 20)
    @Builder.Default
    private String visibility = "PRIVATE";

    /** Display name of the user who created this item (helpful for hospital-shared picks). */
    @Column(name = "created_by_name", length = 150)
    private String createdByName;

    /**
     * Optional link to the hospital's medicines catalogue entry.
     * Null for custom medicines and non-medicine Quick Picks.
     */
    @Column(name = "medicine_id")
    private Long medicineId;

    /** Canonical item title (medicine name for MEDICINE items, title for all other types). */
    @Column(name = "medicine_name", nullable = false, length = 250)
    private String medicineName;

    @Column(name = "medicine_strength", length = 100)
    private String medicineStrength;

    @Column(name = "medicine_form", length = 60)
    private String medicineForm;

    /** Optional medicine route (e.g. Oral, Topical, Inhalation, Ophthalmic, IV, IM, SC). */
    @Column(name = "route", length = 60)
    private String route;

    @Column(name = "dose_am")
    private Double am;

    @Column(name = "dose_noon")
    private Double noon;

    @Column(name = "dose_pm")
    private Double pm;

    /**
     * Food/administration relation: AF, BF, WF, Bedtime, Local, Inhalation, Parenteral, or empty.
     */
    @Column(name = "timing", length = 30)
    private String timing;

    @Column(name = "duration_days")
    private Integer durationDays;

    @Column(name = "sos")
    @Builder.Default
    private Boolean sos = false;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "instructions", columnDefinition = "TEXT")
    private String instructions;

    /**
     * Flexible JSON storing item-type-specific fields (sets, reps, youtubeUrl, precautions,
     * followUpInDays, redFlags, administrationNotes) and doctor-defined customFields.
     */
    @Column(name = "details_json", columnDefinition = "TEXT")
    private String detailsJson;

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
