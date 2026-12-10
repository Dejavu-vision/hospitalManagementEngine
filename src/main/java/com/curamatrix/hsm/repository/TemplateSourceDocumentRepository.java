package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.TemplateSourceDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TemplateSourceDocumentRepository extends JpaRepository<TemplateSourceDocument, Long> {

    Optional<TemplateSourceDocument> findByIdAndTenantId(Long id, Long tenantId);

    Optional<TemplateSourceDocument> findByIdAndTenantIdIsNull(Long id);

    List<TemplateSourceDocument> findTop20ByTenantIdOrderByCreatedAtDesc(Long tenantId);

    List<TemplateSourceDocument> findTop20ByTenantIdIsNullOrderByCreatedAtDesc();
}
