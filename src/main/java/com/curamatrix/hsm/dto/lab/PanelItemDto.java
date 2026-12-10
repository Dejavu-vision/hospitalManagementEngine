package com.curamatrix.hsm.dto.lab;

import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PanelItemDto {
    private Long id;
    private Long childMasterInvestigationId;
    private Long childHospitalInvestigationId;
    private Long childLabServiceId;
    private String code;
    private String name;
    private String sampleType;
    private Integer displayOrder;
    private boolean mandatoryInPanel;
    private boolean independentlyOrderable;
}
