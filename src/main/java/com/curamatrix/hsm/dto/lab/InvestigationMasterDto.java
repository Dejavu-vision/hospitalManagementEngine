package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.time.LocalDateTime;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationMasterDto {
    private Long id;

    @NotBlank(message = "Investigation code is required")
    @Size(max = 60)
    private String code;

    @NotBlank(message = "Investigation name is required")
    @Size(max = 200)
    private String name;

    private Long categoryId;
    private String categoryName;
    private String categoryCode;
    private String subcategory;
    private String description;
    private InvestigationType investigationType;
    private String sampleType;
    private String tubeName;
    private String tubeColor;
    private String specimenRequirements;
    private String collectionInstructions;
    private String processingMethodology;
    private String defaultTurnaroundTime;
    private boolean fastingRequired;
    private MasterInvestigationStatus status;
    private LocalDateTime publishedAt;
    private Long clonedFromId;
    private Long hospitalUsageCount;
    private Boolean hasTemplate;
    private Long activeTemplateId;
    private Integer activeTemplateVersion;
    private Boolean adoptedByCurrentHospital;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<PanelItemDto> panelItems;
}
