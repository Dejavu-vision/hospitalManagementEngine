package com.curamatrix.hsm.dto.request;

import jakarta.validation.constraints.*;
import lombok.Data;

@Data
public class DoctorMedicinePresetRequest {

    private Long medicineId;

    @NotBlank(message = "Medicine name is required")
    @Size(min = 2, max = 250, message = "Medicine name must be between 2 and 250 characters")
    private String medicineName;

    @Size(max = 100, message = "Strength must not exceed 100 characters")
    private String medicineStrength;

    @Size(max = 60, message = "Form must not exceed 60 characters")
    private String medicineForm;

    @DecimalMin(value = "0.0", message = "Morning dose cannot be negative")
    @DecimalMax(value = "100.0", message = "Morning dose is too large")
    private Double am;

    @DecimalMin(value = "0.0", message = "Noon dose cannot be negative")
    @DecimalMax(value = "100.0", message = "Noon dose is too large")
    private Double noon;

    @DecimalMin(value = "0.0", message = "Night dose cannot be negative")
    @DecimalMax(value = "100.0", message = "Night dose is too large")
    private Double pm;

    @Size(max = 30, message = "Timing must not exceed 30 characters")
    private String timing;

    @Min(value = 1, message = "Duration must be at least 1 day")
    @Max(value = 365, message = "Duration cannot exceed 365 days")
    private Integer durationDays;

    private Boolean sos;

    @Size(max = 1000, message = "Instructions must not exceed 1000 characters")
    private String instructions;

    private Boolean pinned;

    private Integer sortOrder;
}
