package com.curamatrix.hsm.dto.response;

import com.curamatrix.hsm.dto.MedicineSearchDto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VoiceRxResponse {

    private String transcript;
    private String detectedLanguage;
    private String provider;
    private String model;
    private List<VoiceRxMedicineItem> medicines;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class VoiceRxMedicineItem {
        private String spokenName;
        private Long medicineId;
        private boolean custom;
        /** MATCHED | AMBIGUOUS | NOT_FOUND */
        private String matchStatus;
        private List<MedicineSearchDto> candidates;
        private String name;
        private String brand;
        private String genericName;
        private String composition;
        private String strength;
        private String form;
        private Integer am;
        private Integer noon;
        private Integer pm;
        private String timing;
        private Integer durationDays;
        private boolean sos;
        private String instructions;
        private int matchScore;
        private boolean needsReview;
        private String reviewReason;
    }
}
