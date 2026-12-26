package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DoctorMedicinePreset;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DoctorMedicinePresetRepository extends JpaRepository<DoctorMedicinePreset, Long> {

    List<DoctorMedicinePreset> findByTenantIdAndDoctorIdOrderByPinnedDescSortOrderAscMedicineNameAsc(
            Long tenantId, Long doctorId);

    Optional<DoctorMedicinePreset> findByIdAndTenantIdAndDoctorId(
            Long id, Long tenantId, Long doctorId);

    Optional<DoctorMedicinePreset> findFirstByTenantIdAndDoctorIdAndMedicineId(
            Long tenantId, Long doctorId, Long medicineId);

    Optional<DoctorMedicinePreset> findFirstByTenantIdAndDoctorIdAndMedicineNameIgnoreCaseAndMedicineStrengthIgnoreCase(
            Long tenantId, Long doctorId, String medicineName, String medicineStrength);
}
