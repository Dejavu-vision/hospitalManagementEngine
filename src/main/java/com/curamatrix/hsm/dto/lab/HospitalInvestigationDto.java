package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.InvestigationType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HospitalInvestigationDto {
    private Long id;
    private Long masterInvestigationId;
    private String masterCode;
    private String masterName;
    private Long labDepartmentId;
    private String labDepartmentName;
    private Long labServiceId;

    @NotBlank(message = "Local investigation code is required")
    @Size(max = 60)
    private String localCode;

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
    private String turnaroundTime;
    private boolean fastingRequired;
    private String reportingPreferencesJson;
    private boolean custom;
    private boolean enabled;
    private boolean active;
    private Long adoptedMasterVersion;
    private BigDecimal standardPrice;
    private List<InvestigationPriceDto> prices;
    private Boolean hasTemplate;
    private Long activeTemplateId;
    private Integer activeTemplateVersion;
    private Long activePublishedVersionId;
    private LocalDateTime updatedAt;
    private List<PanelItemDto> panelItems;
}
