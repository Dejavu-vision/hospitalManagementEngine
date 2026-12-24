package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.MedicineInventory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface MedicineInventoryRepository extends JpaRepository<MedicineInventory, Long> {
    List<MedicineInventory> findByQuantityLessThanEqualOrderByQuantityAsc(int threshold);
    List<MedicineInventory> findByExpiryDateLessThanEqualOrderByExpiryDateAsc(LocalDate date);
}
