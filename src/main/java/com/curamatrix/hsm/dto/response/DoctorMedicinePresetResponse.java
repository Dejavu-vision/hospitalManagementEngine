package com.curamatrix.hsm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DoctorMedicinePresetResponse {
    private Long id;
    private Long medicineId;
    private Boolean isCustom;
    private String medicineName;
    private String medicineStrength;
    private String medicineForm;
    private Double am;
    private Double noon;
    private Double pm;
    private String timing;
    private Integer durationDays;
    private Boolean sos;
    private String instructions;
    private Boolean pinned;
    private Integer sortOrder;
    private LocalDateTime updatedAt;
}
