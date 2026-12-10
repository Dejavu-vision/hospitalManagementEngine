package com.curamatrix.hsm.dto.lab;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LabCategoryDto {
    private Long id;
    private Long tenantId;
    private boolean isGlobal;

    @NotBlank(message = "Category code is required")
    @Size(max = 60)
    private String code;

    @NotBlank(message = "Category name is required")
    @Size(max = 150)
    private String name;

    private Long parentCategoryId;
    private String parentCategoryName;
    private String description;
    private Integer displayOrder;
    private Boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
