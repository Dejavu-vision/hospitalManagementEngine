package com.curamatrix.hsm.helper;

import com.curamatrix.hsm.dto.MedicineSearchDto;
import com.curamatrix.hsm.dto.response.MedicineResponse;
import com.curamatrix.hsm.entity.Medicine;
import org.springframework.stereotype.Component;

@Component
public class MedicineMapper {

    public MedicineSearchDto toDTO(Medicine medicine) {
        return MedicineSearchDto.builder()
                .id(medicine.getId())
                .name(medicine.getName())
                .genericName(medicine.getGenericName())
                .brand(medicine.getBrand())
                .composition(medicine.getComposition())
                .aliases(medicine.getAliases())
                .strength(medicine.getStrength())
                .form(medicine.getForm())
                .category(medicine.getCategory())
                .manufacturer(medicine.getManufacturer())
                .build();
    }

    public MedicineResponse toResponse(Medicine medicine) {
        return MedicineResponse.builder()
                .id(medicine.getId())
                .name(medicine.getName())
                .genericName(medicine.getGenericName())
                .brand(medicine.getBrand())
                .composition(medicine.getComposition())
                .aliases(medicine.getAliases())
                .strength(medicine.getStrength())
                .form(medicine.getForm())
                .category(medicine.getCategory())
                .manufacturer(medicine.getManufacturer())
                .tenantId(medicine.getTenantId())
                .isActive(Boolean.TRUE.equals(medicine.getIsActive()))
                .isInsurancePayable(medicine.getIsInsurancePayable() == null || Boolean.TRUE.equals(medicine.getIsInsurancePayable()))
                .createdBy(medicine.getCreatedBy())
                .updatedBy(medicine.getUpdatedBy())
                .createdAt(medicine.getCreatedAt())
                .updatedAt(medicine.getUpdatedAt())
                .shared(medicine.getTenantId() == null)
                .build();
    }
}
