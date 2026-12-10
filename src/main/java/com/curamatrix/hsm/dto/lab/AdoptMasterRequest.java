package com.curamatrix.hsm.dto.lab;

import lombok.*;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdoptMasterRequest {
    private String localCode;
    private String customName;
    private Long labDepartmentId;
    private BigDecimal standardPrice;
    @Builder.Default
    private boolean copyTemplate = true;
    @Builder.Default
    private boolean copyReferenceRanges = true;
}
