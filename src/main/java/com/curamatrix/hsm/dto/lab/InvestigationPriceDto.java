package com.curamatrix.hsm.dto.lab;

import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationPriceDto {
    private Long id;
    private String priceType; // STANDARD, EMERGENCY, IPD, INSURANCE
    private BigDecimal amount;
    private LocalDate effectiveFrom;
    private boolean active;
}
