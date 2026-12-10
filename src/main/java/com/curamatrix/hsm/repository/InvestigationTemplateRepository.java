package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InvestigationTemplateRepository extends JpaRepository<InvestigationTemplate, Long> {

    Optional<InvestigationTemplate> findByMasterInvestigationIdAndActiveTrue(Long masterInvestigationId);

    Optional<InvestigationTemplate> findByHospitalInvestigationIdAndTenantIdAndActiveTrue(Long hospitalInvestigationId, Long tenantId);

    List<InvestigationTemplate> findByTenantIdAndActiveTrue(Long tenantId);

    List<InvestigationTemplate> findByTenantIdIsNullAndActiveTrue();

    List<InvestigationTemplate> findByMasterInvestigationIdInAndActiveTrue(List<Long> masterIds);

    List<InvestigationTemplate> findByHospitalInvestigationIdInAndTenantIdAndActiveTrue(List<Long> hospitalInvestigationIds, Long tenantId);
}
