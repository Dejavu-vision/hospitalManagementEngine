package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.TemplateType;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationTemplateDto {
    private Long id;
    private Long tenantId;
    private Long masterInvestigationId;
    private Long hospitalInvestigationId;
    private String name;
    private TemplateType templateType;
    private Integer activeVersionNumber;
    private Long activePublishedVersionId;
    private boolean active;
    private TemplateVersionDto activeVersion;
    private List<TemplateVersionDto> versions;
}
