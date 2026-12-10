package com.curamatrix.hsm.dto.lab;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HospitalLabDepartmentDto {
    private Long id;

    @NotBlank(message = "Department code is required")
    @Size(max = 50)
    private String code;

    @NotBlank(message = "Department name is required")
    @Size(max = 150)
    private String name;

    private String description;
    private String headName;
    private Integer turnaroundHours;
    private Boolean active;
}
