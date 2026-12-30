package com.curamatrix.hsm.dto.request;

import jakarta.validation.constraints.*;
import lombok.Data;

@Data
public class DoctorMedicinePresetRequest {

    /**
     * Quick Pick type: MEDICINE (default for backward compat), EXERCISE, YOUTUBE_VIDEO,
     * PATIENT_INSTRUCTION, FOLLOWUP_CARE_PLAN, or CUSTOM.
     */
    @Size(max = 40, message = "Item type must not exceed 40 characters")
    private String itemType;

    @Size(max = 100, message = "Category must not exceed 100 characters")
    private String category;

    /** PRIVATE (default) or HOSPITAL (shared across tenant). */
    @Size(max = 20, message = "Visibility must be PRIVATE or HOSPITAL")
    private String visibility;

    private Long medicineId;

    @NotBlank(message = "Item name is required")
    @Size(min = 2, max = 250, message = "Item name must be between 2 and 250 characters")
    private String medicineName;

    @Size(max = 100, message = "Strength must not exceed 100 characters")
    private String medicineStrength;

    @Size(max = 60, message = "Form must not exceed 60 characters")
    private String medicineForm;

    @Size(max = 60, message = "Route must not exceed 60 characters")
    private String route;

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

    @Size(max = 4000, message = "Description must not exceed 4000 characters")
    private String description;

    @Size(max = 4000, message = "Instructions must not exceed 4000 characters")
    private String instructions;

    /** Flexible JSON object holding type-specific and custom doctor-defined fields. */
    @Size(max = 16000, message = "Details payload is too large")
    private String detailsJson;

    private Boolean pinned;

    private Integer sortOrder;
}
