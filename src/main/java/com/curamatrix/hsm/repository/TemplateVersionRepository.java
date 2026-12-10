package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.TemplateVersion;
import com.curamatrix.hsm.enums.TemplateVersionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TemplateVersionRepository extends JpaRepository<TemplateVersion, Long> {

    List<TemplateVersion> findByTemplateIdOrderByVersionNumberDesc(Long templateId);

    Optional<TemplateVersion> findFirstByTemplateIdAndStatusOrderByVersionNumberDesc(Long templateId, TemplateVersionStatus status);

    @Query("SELECT COALESCE(MAX(v.versionNumber), 0) FROM TemplateVersion v WHERE v.template.id = :templateId")
    Integer findMaxVersionNumber(@Param("templateId") Long templateId);

    @Query("SELECT DISTINCT v FROM TemplateVersion v " +
           "LEFT JOIN FETCH v.template t " +
           "LEFT JOIN FETCH v.parameters p " +
           "WHERE v.id = :id")
    Optional<TemplateVersion> findByIdWithParameters(@Param("id") Long id);
}
