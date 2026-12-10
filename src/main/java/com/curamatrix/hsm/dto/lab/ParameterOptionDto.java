package com.curamatrix.hsm.dto.lab;

import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ParameterOptionDto {
    private Long id;
    private String optionValue;
    private String optionLabel;
    private boolean abnormal;
    private Integer displayOrder;
    private boolean defaultSelected;
}
