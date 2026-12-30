package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DoctorMedicinePreset;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DoctorMedicinePresetRepository extends JpaRepository<DoctorMedicinePreset, Long> {

    List<DoctorMedicinePreset> findByTenantIdAndDoctorIdOrderByPinnedDescSortOrderAscMedicineNameAsc(
            Long tenantId, Long doctorId);

    /** Returns all private items owned by the doctor plus all hospital-shared items for the tenant. */
    @Query("SELECT p FROM DoctorMedicinePreset p " +
           "WHERE p.tenantId = :tenantId " +
           "AND (p.doctorId = :doctorId OR UPPER(COALESCE(p.visibility, 'PRIVATE')) = 'HOSPITAL') " +
           "ORDER BY p.pinned DESC, p.sortOrder ASC, LOWER(p.medicineName) ASC")
    List<DoctorMedicinePreset> findVisibleForDoctor(
            @Param("tenantId") Long tenantId,
            @Param("doctorId") Long doctorId);

    Optional<DoctorMedicinePreset> findByIdAndTenantId(Long id, Long tenantId);

    Optional<DoctorMedicinePreset> findByIdAndTenantIdAndDoctorId(
            Long id, Long tenantId, Long doctorId);

    Optional<DoctorMedicinePreset> findFirstByTenantIdAndDoctorIdAndMedicineId(
            Long tenantId, Long doctorId, Long medicineId);

    Optional<DoctorMedicinePreset> findFirstByTenantIdAndDoctorIdAndMedicineNameIgnoreCaseAndMedicineStrengthIgnoreCase(
            Long tenantId, Long doctorId, String medicineName, String medicineStrength);

    @Query("SELECT p FROM DoctorMedicinePreset p " +
           "WHERE p.tenantId = :tenantId AND p.doctorId = :doctorId " +
           "AND UPPER(COALESCE(p.itemType, 'MEDICINE')) = UPPER(:itemType) " +
           "AND LOWER(p.medicineName) = LOWER(:name) " +
           "AND LOWER(COALESCE(p.medicineStrength, '')) = LOWER(:strength)")
    Optional<DoctorMedicinePreset> findFirstMatchingItem(
            @Param("tenantId") Long tenantId,
            @Param("doctorId") Long doctorId,
            @Param("itemType") String itemType,
            @Param("name") String name,
            @Param("strength") String strength);
}
