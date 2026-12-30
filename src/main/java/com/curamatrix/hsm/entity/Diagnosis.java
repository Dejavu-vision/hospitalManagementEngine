package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.Severity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "diagnoses")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Diagnosis extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "appointment_id", unique = true, nullable = false)
    private Appointment appointment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "doctor_id", nullable = false)
    private Doctor doctor;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String symptoms;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String diagnosis;

    @Column(name = "clinical_notes", columnDefinition = "TEXT")
    private String clinicalNotes;

    @Enumerated(EnumType.STRING)
    private Severity severity;

    @Column(name = "follow_up_date")
    private LocalDate followUpDate;

    @Column(name = "temperature", length = 20)
    private String temperature;

    @Column(name = "blood_pressure", length = 20)
    private String bloodPressure;

    @Column(name = "weight", length = 20)
    private String weight;

    @Column(name = "investigations", columnDefinition = "TEXT")
    private String investigations;

    /**
     * Flexible JSON array of selected Quick Picks (Exercises, YouTube Videos, Patient Instructions,
     * Follow-up/Care Plans, Custom Items) attached to this consultation for persistence,
     * amendment reload, summary display, and patient printouts.
     */
    @Column(name = "quick_picks_json", columnDefinition = "TEXT")
    private String quickPicksJson;

    @OneToMany(mappedBy = "diagnosis", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<Prescription> prescriptions = new ArrayList<>();

    @Column(name = "amended")
    @Builder.Default
    private Boolean amended = false;

    @Column(name = "amended_at")
    private LocalDateTime amendedAt;

    @Column(name = "amended_by", length = 150)
    private String amendedBy;

    @Column(name = "amendment_reason", columnDefinition = "TEXT")
    private String amendmentReason;

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;
}
