package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationMaster;
import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InvestigationMasterRepository extends JpaRepository<InvestigationMaster, Long> {

    Optional<InvestigationMaster> findByCode(String code);

    boolean existsByCode(String code);

    @Query("SELECT m FROM InvestigationMaster m LEFT JOIN FETCH m.category c " +
           "WHERE (:status IS NULL OR m.status = :status) " +
           "AND (:categoryId IS NULL OR c.id = :categoryId) " +
           "AND (:type IS NULL OR m.investigationType = :type) " +
           "AND (:q IS NULL OR LOWER(m.name) LIKE LOWER(CONCAT('%', :q, '%')) OR LOWER(m.code) LIKE LOWER(CONCAT('%', :q, '%')))")
    Page<InvestigationMaster> searchMasters(@Param("q") String q,
                                            @Param("categoryId") Long categoryId,
                                            @Param("type") InvestigationType type,
                                            @Param("status") MasterInvestigationStatus status,
                                            Pageable pageable);

    @Query("SELECT m FROM InvestigationMaster m LEFT JOIN FETCH m.category c WHERE m.id = :id")
    Optional<InvestigationMaster> findByIdWithCategory(@Param("id") Long id);
}
