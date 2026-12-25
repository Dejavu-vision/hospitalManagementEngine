package com.curamatrix.hsm.dto.request;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class MedicineResolutionRequest {

    private List<DictatedMedicineItem> items;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DictatedMedicineItem {
        private String spokenName;
        private String strength;
        private String form;
    }
}
