package com.curamatrix.hsm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class MedicineRequest {

    @NotBlank(message = "Medicine name is required")
    @Size(min = 2, max = 200, message = "Medicine name must be between 2 and 200 characters")
    private String name;

    @Size(max = 200, message = "Generic name must not exceed 200 characters")
    private String genericName;

    @Size(max = 200, message = "Brand must not exceed 200 characters")
    private String brand;

    @Size(max = 1000, message = "Composition must not exceed 1000 characters")
    private String composition;

    @Size(max = 1000, message = "Aliases must not exceed 1000 characters")
    private String aliases;

    @Size(max = 100, message = "Strength must not exceed 100 characters")
    private String strength;

    @Size(max = 60, message = "Dosage form must not exceed 60 characters")
    private String form;

    @Size(max = 100, message = "Category must not exceed 100 characters")
    private String category;

    @Size(max = 200, message = "Manufacturer must not exceed 200 characters")
    private String manufacturer;

    private Boolean isActive = true;

    private Boolean isInsurancePayable = true;
}
