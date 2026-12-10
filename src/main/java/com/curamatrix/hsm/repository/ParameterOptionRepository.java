package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.ParameterOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ParameterOptionRepository extends JpaRepository<ParameterOption, Long> {

    List<ParameterOption> findByTemplateParameterIdOrderByDisplayOrderAsc(Long templateParameterId);
}
