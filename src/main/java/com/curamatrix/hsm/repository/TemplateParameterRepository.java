package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.TemplateParameter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface TemplateParameterRepository extends JpaRepository<TemplateParameter, Long> {

    List<TemplateParameter> findByTemplateVersionIdOrderByDisplayOrderAsc(Long templateVersionId);

    @Query("SELECT DISTINCT tp FROM TemplateParameter tp " +
           "LEFT JOIN FETCH tp.options " +
           "WHERE tp.templateVersion.id = :versionId ORDER BY tp.displayOrder ASC")
    List<TemplateParameter> findByVersionWithOptions(@Param("versionId") Long versionId);
}
