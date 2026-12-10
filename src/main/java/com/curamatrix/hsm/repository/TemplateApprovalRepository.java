package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.TemplateApproval;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TemplateApprovalRepository extends JpaRepository<TemplateApproval, Long> {

    List<TemplateApproval> findByTemplateVersionIdOrderByActionAtDesc(Long templateVersionId);
}
