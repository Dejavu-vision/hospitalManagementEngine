package com.curamatrix.hsm.dto.lab;

import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationPanelDto {
    private Long id;
    private Long masterInvestigationId;
    private Long hospitalInvestigationId;
    private String code;
    private String name;
    private String description;
    private boolean allowIndividualOrder;
    private List<PanelItemDto> items;
}
