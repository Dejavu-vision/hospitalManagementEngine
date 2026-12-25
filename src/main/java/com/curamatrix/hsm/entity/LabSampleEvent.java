package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.SampleTrackingStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(name = "lab_sample_events", indexes = {
        @Index(name = "idx_sample_event_test", columnList = "lab_test_id, performed_at"),
        @Index(name = "idx_sample_event_batch", columnList = "dispatch_batch_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LabSampleEvent extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_test_id", nullable = false)
    private LabTest labTest;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dispatch_batch_id")
    private SampleDispatchBatch dispatchBatch;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private SampleTrackingStatus status;

    @Column(name = "barcode", length = 100)
    private String barcode;

    @Column(name = "location", length = 150)
    private String location;

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    private String rejectionReason;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "performed_by", nullable = false)
    private User performedBy;

    @Column(name = "performed_at", nullable = false, updatable = false)
    @CreationTimestamp
    private LocalDateTime performedAt;
}
