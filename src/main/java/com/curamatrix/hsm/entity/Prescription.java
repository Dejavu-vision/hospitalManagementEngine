package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "prescriptions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Prescription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "diagnosis_id", nullable = false)
    private Diagnosis diagnosis;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "medicine_id", nullable = true)
    private Medicine medicine;

    @Column(name = "custom_medicine_name", length = 255)
    private String customMedicineName;

    @Column(name = "custom_medicine_strength", length = 100)
    private String customMedicineStrength;

    @Column(name = "custom_medicine_form", length = 60)
    private String customMedicineForm;

    /**
     * Original dictated medicine name preserved for audit trail (AI Scribe / Voice Rx).
     */
    @Column(name = "dictated_medicine_name", length = 255)
    private String dictatedMedicineName;

    /**
     * Explicitly confirmed by the prescribing doctor before finalizing.
     */
    @Column(name = "draft_confirmed")
    private Boolean draftConfirmed;

    @Column(nullable = false)
    private String dosage;

    @Column(nullable = false)
    private String frequency;

    @Column(name = "duration_days", nullable = false)
    private Integer durationDays;

    @Column(columnDefinition = "TEXT")
    private String instructions;
}
