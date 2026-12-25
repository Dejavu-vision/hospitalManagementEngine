package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.DiagnosticDomain;
import com.curamatrix.hsm.enums.DiagnosticOrderStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "diagnostic_orders", uniqueConstraints = {
    @UniqueConstraint(name = "uk_diag_order_num_tenant", columnNames = {"order_number", "tenant_id"})
}, indexes = {
    @Index(name = "idx_diag_order_tenant_status", columnList = "tenant_id, domain, status"),
    @Index(name = "idx_diag_order_patient", columnList = "tenant_id, patient_id"),
    @Index(name = "idx_diag_order_appt", columnList = "tenant_id, appointment_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DiagnosticOrder extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_number", nullable = false, length = 60)
    private String orderNumber;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id", nullable = false)
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "appointment_id")
    private Appointment appointment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ipd_admission_id")
    private IpdAdmission ipdAdmission;

    @Column(name = "consultation_id")
    private Long consultationId;

    @Column(name = "is_supplementary")
    @Builder.Default
    private Boolean supplementary = false;

    @Column(name = "supplementary_reason", columnDefinition = "TEXT")
    private String supplementaryReason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "doctor_id")
    private Doctor doctor;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false)
    private DiagnosticService service;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private DiagnosticDomain domain;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    @Builder.Default
    private DiagnosticOrderStatus status = DiagnosticOrderStatus.ORDERED;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String priority = "ROUTINE"; // ROUTINE, URGENT, STAT

    @Column(name = "clinical_indication", columnDefinition = "TEXT")
    private String clinicalIndication;

    @Column(name = "quoted_price", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal quotedPrice = BigDecimal.ZERO;

    @Column(name = "payment_status", nullable = false, length = 20)
    @Builder.Default
    private String paymentStatus = "PENDING"; // PENDING, PARTIAL, PAID, NOT_REQUIRED

    @Column(name = "fulfillment_type", length = 20)
    @Builder.Default
    private String fulfillmentType = "IN_HOUSE"; // IN_HOUSE, OUTSOURCED, EXTERNAL

    @Column(name = "partner_lab_name", length = 150)
    private String partnerLabName;

    @Column(name = "billing_id")
    private Long billingId;

    @Column(name = "invoice_number", length = 60)
    private String invoiceNumber;

    @Column(name = "receipt_number", length = 60)
    private String receiptNumber;

    @Column(name = "paid_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal paidAmount = BigDecimal.ZERO;

    @Column(name = "discount_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Column(name = "payment_method", length = 30)
    private String paymentMethod;

    @Column(name = "payment_reference", length = 120)
    private String paymentReference;

    @Column(name = "paid_at")
    private LocalDateTime paidAt;

    @Column(name = "paid_by", length = 150)
    private String paidBy;

    @Column(name = "cancellation_reason", columnDefinition = "TEXT")
    private String cancellationReason;

    @Column(name = "ordered_by", length = 150)
    private String orderedBy;

    @CreationTimestamp
    @Column(name = "ordered_at", updatable = false)
    private LocalDateTime orderedAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
