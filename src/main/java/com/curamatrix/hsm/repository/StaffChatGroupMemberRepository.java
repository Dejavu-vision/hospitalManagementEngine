package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.StaffChatGroupMember;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StaffChatGroupMemberRepository extends JpaRepository<StaffChatGroupMember, Long> {
    List<StaffChatGroupMember> findAllByGroupId(Long groupId);
    List<StaffChatGroupMember> findAllByTenantIdAndUserId(Long tenantId, Long userId);
    boolean existsByGroupIdAndUserId(Long groupId, Long userId);
}
