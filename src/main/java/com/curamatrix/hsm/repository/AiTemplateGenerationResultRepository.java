package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.AiTemplateGenerationResult;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiTemplateGenerationResultRepository extends JpaRepository<AiTemplateGenerationResult, Long> {

    Optional<AiTemplateGenerationResult> findFirstByRequestIdOrderByCreatedAtDesc(Long requestId);

    List<AiTemplateGenerationResult> findByRequestIdOrderByCreatedAtDesc(Long requestId);
}
