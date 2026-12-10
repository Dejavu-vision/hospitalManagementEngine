package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.HospitalInvestigation;
import com.curamatrix.hsm.enums.InvestigationType;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public interface HospitalInvestigationRepository
        extends JpaRepository<HospitalInvestigation, Long>, JpaSpecificationExecutor<HospitalInvestigation> {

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

    default Page<HospitalInvestigation> searchHospitalInvestigations(Long tenantId,
                                                                     String q,
                                                                     Long categoryId,
                                                                     InvestigationType type,
                                                                     boolean enabledOnly,
                                                                     Pageable pageable) {
        return findAll((root, query, cb) -> {
            if (query != null && !Long.class.equals(query.getResultType()) && !long.class.equals(query.getResultType())) {
                root.fetch("category", JoinType.LEFT);
            }
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (enabledOnly) {
                predicates.add(cb.isTrue(root.get("enabled")));
                predicates.add(cb.isTrue(root.get("active")));
            }
            if (categoryId != null) {
                predicates.add(cb.equal(root.get("category").get("id"), categoryId));
            }
            if (type != null) {
                predicates.add(cb.equal(root.get("investigationType"), type));
            }
            if (q != null && !q.isBlank()) {
                String pattern = "%" + q.trim().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), pattern),
                        cb.like(cb.lower(root.get("localCode")), pattern)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        }, pageable);
    }

    @Query("SELECT h.masterInvestigation.id FROM HospitalInvestigation h WHERE h.tenantId = :tenantId AND h.masterInvestigation IS NOT NULL AND h.active = true")
    List<Long> findAdoptedMasterIdsByTenantId(@Param("tenantId") Long tenantId);
}
