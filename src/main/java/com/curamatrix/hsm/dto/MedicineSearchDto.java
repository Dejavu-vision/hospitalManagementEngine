package com.curamatrix.hsm.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class MedicineSearchDto {

    private Long id;
    private String name;
    private String genericName;
    private String brand;
    private String composition;
    private String aliases;
    private String strength;
    private String form;
    private String category;
    private String manufacturer;
}
