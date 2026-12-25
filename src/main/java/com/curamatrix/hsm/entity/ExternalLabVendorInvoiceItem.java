package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.LabBillingResponsibility;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

@Entity
@Table(name = "external_lab_vendor_invoice_items", uniqueConstraints = {
        @UniqueConstraint(name = "uk_vendor_inv_item_lab_test", columnNames = {"lab_test_id"})
}, indexes = {
        @Index(name = "idx_vendor_inv_item_inv", columnList = "vendor_invoice_id"),
        @Index(name = "idx_vendor_inv_item_partner", columnList = "tenant_id, external_lab_partner_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExternalLabVendorInvoiceItem extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "vendor_invoice_id", nullable = false)
    private ExternalLabVendorInvoice vendorInvoice;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_test_id", nullable = false)
    private LabTest labTest;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "external_lab_partner_id", nullable = false)
    private ExternalLabPartner partner;

    @Column(name = "test_name", length = 200)
    private String testName;

    @Column(name = "purchase_cost", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal purchaseCost = BigDecimal.ZERO;

    @Column(name = "patient_charged_amount", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal patientChargedAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_responsibility", length = 30)
    private LabBillingResponsibility billingResponsibility;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;
}
