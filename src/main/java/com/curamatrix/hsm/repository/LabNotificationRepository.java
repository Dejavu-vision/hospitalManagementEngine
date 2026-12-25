package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.LabNotification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LabNotificationRepository extends JpaRepository<LabNotification, Long> {
    List<LabNotification> findTop100ByTenantIdOrderByCreatedAtDesc(Long tenantId);
    List<LabNotification> findTop100ByTenantIdAndRecipientUserIdOrderByCreatedAtDesc(Long tenantId, Long recipientUserId);
    Optional<LabNotification> findByIdAndTenantId(Long id, Long tenantId);
    long countByTenantIdAndCriticalTrueAndAcknowledgedAtIsNull(Long tenantId);
}
