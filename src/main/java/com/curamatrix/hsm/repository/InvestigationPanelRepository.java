package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.InvestigationPanel;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InvestigationPanelRepository extends JpaRepository<InvestigationPanel, Long> {

    Optional<InvestigationPanel> findByMasterInvestigationId(Long masterInvestigationId);

    Optional<InvestigationPanel> findByHospitalInvestigationIdAndTenantId(Long hospitalInvestigationId, Long tenantId);

    @Query("SELECT DISTINCT p FROM InvestigationPanel p LEFT JOIN FETCH p.items i WHERE p.masterInvestigation.id = :masterId")
    Optional<InvestigationPanel> findByMasterInvestigationIdWithItems(@Param("masterId") Long masterId);

    @Query("SELECT DISTINCT p FROM InvestigationPanel p LEFT JOIN FETCH p.items i WHERE p.hospitalInvestigation.id = :hospInvId AND p.tenantId = :tenantId")
    Optional<InvestigationPanel> findByHospitalInvestigationIdWithItems(@Param("hospInvId") Long hospInvId, @Param("tenantId") Long tenantId);

    List<InvestigationPanel> findByTenantIdAndActiveTrue(Long tenantId);
}
