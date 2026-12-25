package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.Medicine;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MedicineRepository extends JpaRepository<Medicine, Long> {

    /**
     * Hospital-scoped search across active medicines (includes legacy shared rows where tenantId IS NULL).
     * Searches name, generic name, brand, composition, manufacturer, category, and strength.
     */
    @Query("""
        SELECT m FROM Medicine m
        WHERE m.isActive = true
        AND (m.tenantId = :tenantId OR m.tenantId IS NULL)
        AND (
            LOWER(m.name) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.genericName, '')) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.brand, '')) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.composition, '')) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.aliases, '')) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.manufacturer, '')) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.category, '')) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(COALESCE(m.strength, '')) LIKE LOWER(CONCAT('%', :query, '%'))
        )
        ORDER BY
            CASE
                WHEN LOWER(m.name) LIKE LOWER(CONCAT(:query, '%')) THEN 1
                WHEN LOWER(COALESCE(m.genericName, '')) LIKE LOWER(CONCAT(:query, '%')) THEN 2
                WHEN LOWER(COALESCE(m.brand, '')) LIKE LOWER(CONCAT(:query, '%')) THEN 3
                WHEN LOWER(COALESCE(m.aliases, '')) LIKE LOWER(CONCAT('%', :query, '%')) THEN 4
                ELSE 5
            END,
            (SELECT COUNT(p.id) FROM Prescription p WHERE p.medicine = m AND p.diagnosis.tenantId = :tenantId) DESC,
            m.name ASC
        """)
    List<Medicine> searchActiveForTenant(@Param("query") String query,
                                         @Param("tenantId") Long tenantId,
                                         Pageable pageable);

    @Query("""
        SELECT m FROM Medicine m
        WHERE m.isActive = true
        AND (m.tenantId = :tenantId OR m.tenantId IS NULL)
        ORDER BY
            (SELECT COUNT(p.id) FROM Prescription p WHERE p.medicine = m AND p.diagnosis.tenantId = :tenantId) DESC,
            m.name ASC
        """)
    List<Medicine> findActiveForTenant(@Param("tenantId") Long tenantId, Pageable pageable);

    @Query("""
        SELECT m FROM Medicine m
        WHERE (m.tenantId = :tenantId OR m.tenantId IS NULL)
        AND (:active IS NULL OR m.isActive = :active)
        AND (CAST(:form AS string) IS NULL OR UPPER(COALESCE(m.form, '')) = UPPER(CAST(:form AS string)))
        AND (CAST(:category AS string) IS NULL OR LOWER(COALESCE(m.category, '')) = LOWER(CAST(:category AS string)))
        AND (CAST(:search AS string) IS NULL OR
            LOWER(m.name) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) OR
            LOWER(COALESCE(m.genericName, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) OR
            LOWER(COALESCE(m.brand, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) OR
            LOWER(COALESCE(m.composition, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) OR
            LOWER(COALESCE(m.aliases, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) OR
            LOWER(COALESCE(m.manufacturer, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')) OR
            LOWER(COALESCE(m.strength, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        ORDER BY m.name ASC, m.strength ASC
        """)
    List<Medicine> listForTenant(@Param("tenantId") Long tenantId,
                                 @Param("search") String search,
                                 @Param("form") String form,
                                 @Param("category") String category,
                                 @Param("active") Boolean active);

    @Query("""
        SELECT m FROM Medicine m
        WHERE (m.tenantId = :tenantId OR m.tenantId IS NULL)
        AND LOWER(m.name) = LOWER(:name)
        AND LOWER(COALESCE(m.strength, '')) = LOWER(:strength)
        AND LOWER(COALESCE(m.form, '')) = LOWER(:form)
        """)
    Optional<Medicine> findDuplicate(@Param("tenantId") Long tenantId,
                                     @Param("name") String name,
                                     @Param("strength") String strength,
                                     @Param("form") String form);

    @Query("SELECT m FROM Medicine m WHERE m.id = :id AND (m.tenantId = :tenantId OR m.tenantId IS NULL)")
    Optional<Medicine> findByIdForTenant(@Param("id") Long id, @Param("tenantId") Long tenantId);

    @Query("SELECT m FROM Medicine m WHERE m.id = :id AND m.isActive = true AND (m.tenantId = :tenantId OR m.tenantId IS NULL)")
    Optional<Medicine> findActiveByIdForTenant(@Param("id") Long id, @Param("tenantId") Long tenantId);

    // Legacy methods kept for backward compatibility
    @Query("""
        SELECT m FROM Medicine m
        WHERE m.isActive = true
        AND (
            LOWER(m.name) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(m.genericName) LIKE LOWER(CONCAT('%', :query, '%'))
            OR LOWER(m.brand) LIKE LOWER(CONCAT('%', :query, '%'))
        )
        ORDER BY
            CASE
                WHEN LOWER(m.name) LIKE LOWER(CONCAT(:query, '%')) THEN 1
                WHEN LOWER(m.genericName) LIKE LOWER(CONCAT(:query, '%')) THEN 2
                ELSE 3
            END,
            m.name ASC
        """)
    List<Medicine> searchMedicines(@Param("query") String query, Pageable pageable);

    List<Medicine> findByNameStartingWithIgnoreCase(String name, Pageable pageable);
}
