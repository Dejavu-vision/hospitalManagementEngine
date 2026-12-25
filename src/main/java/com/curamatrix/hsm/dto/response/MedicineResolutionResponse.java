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
public class MedicineResolutionResponse {

    private Long tenantId;
    private List<MedicineResolutionResult> results;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MedicineResolutionResult {
        /** Original dictated medicine name preserved verbatim for audit. */
        private String spokenName;
        private String spokenStrength;
        private String spokenForm;
        /** MATCHED | AMBIGUOUS | NOT_FOUND */
        private String status;
        /** Populated ONLY when status == MATCHED (single unambiguous active hospital record). */
        private MedicineSearchDto matchedMedicine;
        /** Matching hospital catalogue records when status == AMBIGUOUS (doctor must select). */
        private List<MedicineSearchDto> candidates;
        /** Clear explanation of match, ambiguity, or clarification needed. */
        private String reason;
    }
}
