package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ReferenceRange;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReferenceRangeRepository extends JpaRepository<ReferenceRange, Long> {

    List<ReferenceRange> findByTemplateParameterIdAndActiveTrueOrderByIdAsc(Long templateParameterId);

    List<ReferenceRange> findByTemplateParameterIdInAndActiveTrue(List<Long> templateParameterIds);

    List<ReferenceRange> findByHospitalInvestigationIdAndTenantIdAndActiveTrueOrderByParameterCodeAscIdAsc(
            Long hospitalInvestigationId, Long tenantId);

    List<ReferenceRange> findByHospitalInvestigationIdAndTenantIdAndParameterCodeAndActiveTrue(
            Long hospitalInvestigationId, Long tenantId, String parameterCode);

    List<ReferenceRange> findByTenantIdAndActiveTrueOrderByParameterCodeAscIdAsc(Long tenantId);
}
