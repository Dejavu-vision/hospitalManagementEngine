package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.HospitalInvestigation;
import com.curamatrix.hsm.enums.InvestigationType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface HospitalInvestigationRepository extends JpaRepository<HospitalInvestigation, Long> {

    Optional<HospitalInvestigation> findByIdAndTenantId(Long id, Long tenantId);

    Optional<HospitalInvestigation> findByLocalCodeAndTenantId(String localCode, Long tenantId);

    Optional<HospitalInvestigation> findByMasterInvestigationIdAndTenantId(Long masterId, Long tenantId);

    Optional<HospitalInvestigation> findByLabServiceIdAndTenantId(Long labServiceId, Long tenantId);

    List<HospitalInvestigation> findByMasterInvestigationId(Long masterId);

    @Query("SELECT COUNT(DISTINCT h.tenantId) FROM HospitalInvestigation h WHERE h.masterInvestigation.id = :masterId AND h.active = true")
    long countDistinctTenantsByMasterId(@Param("masterId") Long masterId);

    @Query("SELECT h.masterInvestigation.id, COUNT(DISTINCT h.tenantId) FROM HospitalInvestigation h WHERE h.masterInvestigation.id IN :masterIds AND h.active = true GROUP BY h.masterInvestigation.id")
    List<Object[]> countTenantsByMasterIds(@Param("masterIds") List<Long> masterIds);

    @Query("SELECT h FROM HospitalInvestigation h " +
           "LEFT JOIN FETCH h.category " +
           "LEFT JOIN FETCH h.labDepartment " +
           "LEFT JOIN FETCH h.labService " +
           "LEFT JOIN FETCH h.masterInvestigation " +
           "WHERE h.id = :id AND h.tenantId = :tenantId")
    Optional<HospitalInvestigation> findDetailedByIdAndTenantId(@Param("id") Long id, @Param("tenantId") Long tenantId);

    @Query("SELECT h FROM HospitalInvestigation h LEFT JOIN FETCH h.category c " +
           "WHERE h.tenantId = :tenantId " +
           "AND (:enabledOnly = false OR (h.enabled = true AND h.active = true)) " +
           "AND (:categoryId IS NULL OR c.id = :categoryId) " +
           "AND (:type IS NULL OR h.investigationType = :type) " +
           "AND (:q IS NULL OR LOWER(h.name) LIKE LOWER(CONCAT('%', :q, '%')) OR LOWER(h.localCode) LIKE LOWER(CONCAT('%', :q, '%')))")
    Page<HospitalInvestigation> searchHospitalInvestigations(@Param("tenantId") Long tenantId,
                                                             @Param("q") String q,
                                                             @Param("categoryId") Long categoryId,
                                                             @Param("type") InvestigationType type,
                                                             @Param("enabledOnly") boolean enabledOnly,
                                                             Pageable pageable);

    @Query("SELECT h.masterInvestigation.id FROM HospitalInvestigation h WHERE h.tenantId = :tenantId AND h.masterInvestigation IS NOT NULL AND h.active = true")
    List<Long> findAdoptedMasterIdsByTenantId(@Param("tenantId") Long tenantId);
}
