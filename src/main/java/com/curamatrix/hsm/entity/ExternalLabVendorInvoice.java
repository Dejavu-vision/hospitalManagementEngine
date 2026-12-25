package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.VendorInvoiceStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "external_lab_vendor_invoices", uniqueConstraints = {
        @UniqueConstraint(name = "uk_vendor_inv_num_tenant", columnNames = {"invoice_number", "tenant_id"})
}, indexes = {
        @Index(name = "idx_vendor_inv_tenant_status", columnList = "tenant_id, status"),
        @Index(name = "idx_vendor_inv_partner", columnList = "tenant_id, external_lab_partner_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExternalLabVendorInvoice extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "invoice_number", nullable = false, length = 50)
    private String invoiceNumber;

    @Column(name = "vendor_invoice_ref", length = 100)
    private String vendorInvoiceRef;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "external_lab_partner_id", nullable = false)
    private ExternalLabPartner partner;

    @Column(name = "invoice_date", nullable = false)
    private LocalDate invoiceDate;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal totalAmount = BigDecimal.ZERO;

    @Column(name = "paid_amount", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal paidAmount = BigDecimal.ZERO;

    @Column(name = "outstanding_amount", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal outstandingAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private VendorInvoiceStatus status = VendorInvoiceStatus.SUBMITTED;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @Version
    @org.hibernate.annotations.ColumnDefault("0")
    @Builder.Default
    private Long version = 0L;

    @OneToMany(mappedBy = "vendorInvoice", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<ExternalLabVendorInvoiceItem> items = new ArrayList<>();

    @OneToMany(mappedBy = "vendorInvoice", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<ExternalLabVendorPayment> payments = new ArrayList<>();

    @Column(name = "created_at", updatable = false)
    @CreationTimestamp
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
