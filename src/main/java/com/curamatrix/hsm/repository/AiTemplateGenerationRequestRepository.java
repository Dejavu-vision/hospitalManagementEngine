package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.AiTemplateGenerationRequest;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiTemplateGenerationRequestRepository extends JpaRepository<AiTemplateGenerationRequest, Long> {

    Optional<AiTemplateGenerationRequest> findByIdAndTenantId(Long id, Long tenantId);

    Optional<AiTemplateGenerationRequest> findByIdAndTenantIdIsNull(Long id);

    List<AiTemplateGenerationRequest> findTop25ByTenantIdAndTargetScopeAndTargetInvestigationIdOrderByCreatedAtDesc(
            Long tenantId, String targetScope, Long targetInvestigationId);

    List<AiTemplateGenerationRequest> findTop25ByTenantIdIsNullAndTargetScopeAndTargetInvestigationIdOrderByCreatedAtDesc(
            String targetScope, Long targetInvestigationId);

    List<AiTemplateGenerationRequest> findTop25ByTenantIdOrderByCreatedAtDesc(Long tenantId);

    List<AiTemplateGenerationRequest> findTop25ByTenantIdIsNullOrderByCreatedAtDesc();
}
