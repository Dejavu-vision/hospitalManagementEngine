package com.curamatrix.hsm.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

@Data
public class PrescriptionItemRequest {
    /**
     * Optional when customMedicineName is provided for medicines not yet in the catalogue.
     */
    private Long medicineId;

    private String customMedicineName;
    private String customMedicineStrength;
    private String customMedicineForm;

    /**
     * Original dictated medicine name (AI Scribe / Voice Rx) preserved for audit.
     */
    private String dictatedMedicineName;

    /**
     * Whether the prescribing doctor explicitly confirmed this item (true by default for manual entry).
     */
    private Boolean draftConfirmed;

    private String dosage;

    private String frequency;

    @Positive(message = "Duration must be positive")
    private Integer durationDays;

    private String instructions;
}
