package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationMaster;
import com.curamatrix.hsm.enums.InvestigationType;
import com.curamatrix.hsm.enums.MasterInvestigationStatus;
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

public interface InvestigationMasterRepository
        extends JpaRepository<InvestigationMaster, Long>, JpaSpecificationExecutor<InvestigationMaster> {

    Optional<InvestigationMaster> findByCode(String code);

    boolean existsByCode(String code);

    default Page<InvestigationMaster> searchMasters(String q,
                                                    Long categoryId,
                                                    InvestigationType type,
                                                    MasterInvestigationStatus status,
                                                    Pageable pageable) {
        return findAll((root, query, cb) -> {
            if (query != null && !Long.class.equals(query.getResultType()) && !long.class.equals(query.getResultType())) {
                root.fetch("category", JoinType.LEFT);
            }
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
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
                        cb.like(cb.lower(root.get("code")), pattern)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        }, pageable);
    }

    @Query("SELECT m FROM InvestigationMaster m LEFT JOIN FETCH m.category c WHERE m.id = :id")
    Optional<InvestigationMaster> findByIdWithCategory(@Param("id") Long id);
}
