package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "bed_allocations", indexes = {
    @Index(name = "idx_balloc_tenant_current", columnList = "tenant_id, is_current"),
    @Index(name = "idx_balloc_adm_current", columnList = "admission_id, is_current, tenant_id"),
    @Index(name = "idx_balloc_bed_current", columnList = "bed_id, is_current, tenant_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BedAllocation extends TenantAwareEntity {
    
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admission_id", nullable = false)
    private IpdAdmission admission;
    
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bed_id", nullable = false)
    private Bed bed;
    
    @Column(name = "start_time", nullable = false)
    private LocalDateTime startTime;
    
    @Column(name = "end_time")
    private LocalDateTime endTime;
    
    @Column(name = "is_current", nullable = false)
    private Boolean isCurrent;
    
    @Column(name = "daily_price_at_time", precision = 10, scale = 2)
    private BigDecimal dailyPriceAtTime;
    
    @Column(name = "nursing_charge_at_time", precision = 10, scale = 2)
    private BigDecimal nursingChargeAtTime;
    
    @Column(name = "diet_charge_at_time", precision = 10, scale = 2)
    private BigDecimal dietChargeAtTime;

    @Version
    @org.hibernate.annotations.ColumnDefault("0")
    @Builder.Default
    private Long version = 0L;
    
    @Column(name = "transfer_reason")
    private String transferReason;
}
