package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Hospital-specific configurable IPD tariff and bed-charging policy.
 * Eliminates hardcoded charging rules across hospitals.
 */
@Entity
@Table(name = "ipd_billing_policies",
        uniqueConstraints = @UniqueConstraint(name = "uk_ipd_policy_tenant", columnNames = {"tenant_id"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IpdBillingPolicy extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** HIGHER_CATEGORY_SAME_DAY | MIDNIGHT_CENSUS | PRO_RATA_HOURLY */
    @Column(name = "charging_rule", nullable = false, length = 40)
    @Builder.Default
    private String chargingRule = "HIGHER_CATEGORY_SAME_DAY";

    /** Grace period in hours past checkout cutoff before charging an extra day */
    @Column(name = "grace_period_hours", nullable = false)
    @Builder.Default
    private Integer gracePeriodHours = 2;

    /** Hour of day (0-23) used as billing cutoff/census hour */
    @Column(name = "checkout_cutoff_hour", nullable = false)
    @Builder.Default
    private Integer checkoutCutoffHour = 12;

    @Column(name = "charge_day_one_on_admission", nullable = false)
    @Builder.Default
    private Boolean chargeDayOneOnAdmission = true;

    @Column(name = "auto_post_nursing_charge", nullable = false)
    @Builder.Default
    private Boolean autoPostNursingCharge = false;

    @Column(name = "auto_post_diet_charge", nullable = false)
    @Builder.Default
    private Boolean autoPostDietCharge = false;

    @Column(name = "allow_temp_bed_reservation", nullable = false)
    @Builder.Default
    private Boolean allowTempBedReservation = true;

    /** Discounts above this % require Admin approval */
    @Column(name = "discount_approval_threshold_pct", precision = 5, scale = 2, nullable = false)
    @Builder.Default
    private BigDecimal discountApprovalThresholdPct = BigDecimal.valueOf(10);

    @Column(name = "updated_by", length = 150)
    private String updatedBy;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
