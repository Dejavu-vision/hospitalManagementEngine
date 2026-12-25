package com.curamatrix.hsm.dto.response;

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
        private String name;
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
