package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.StaffChatGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StaffChatGroupRepository extends JpaRepository<StaffChatGroup, Long> {
    List<StaffChatGroup> findAllByTenantIdOrderByIsDefaultDescCreatedAtAsc(Long tenantId);
    Optional<StaffChatGroup> findFirstByTenantIdAndIsDefaultTrue(Long tenantId);
}
