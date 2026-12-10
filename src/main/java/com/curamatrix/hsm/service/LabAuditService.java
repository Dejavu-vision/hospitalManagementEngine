package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.InvestigationAuditLogDto;
import com.curamatrix.hsm.entity.InvestigationAuditLog;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.repository.InvestigationAuditLogRepository;
import com.curamatrix.hsm.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class LabAuditService {

    private final InvestigationAuditLogRepository auditLogRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public void record(Long tenantId, String entityType, Long entityId, String action, String summary, Object beforeObj, Object afterObj) {
        try {
            User actor = resolveCurrentUser();
            InvestigationAuditLog entry = InvestigationAuditLog.builder()
                    .tenantId(tenantId)
                    .entityType(entityType)
                    .entityId(entityId)
                    .action(action)
                    .actorUserId(actor != null ? actor.getId() : null)
                    .actorEmail(actor != null ? actor.getEmail() : resolvePrincipalName())
                    .summary(summary != null && summary.length() > 500 ? summary.substring(0, 500) : summary)
                    .beforeStateJson(toJson(beforeObj))
                    .afterStateJson(toJson(afterObj))
                    .build();
            auditLogRepository.save(entry);
        } catch (Exception e) {
            log.warn("Non-fatal audit log failure for {} #{}: {}", entityType, entityId, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public Page<InvestigationAuditLogDto> getLogs(Long tenantId, String entityType, Long entityId, Pageable pageable) {
        Page<InvestigationAuditLog> page;
        if (entityType != null && entityId != null) {
            page = auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(entityType, entityId, pageable);
        } else if (tenantId == null) {
            page = auditLogRepository.findByTenantIdIsNullOrderByCreatedAtDesc(pageable);
        } else {
            page = auditLogRepository.findByTenantIdOrderByCreatedAtDesc(tenantId, pageable);
        }
        return page.map(l -> InvestigationAuditLogDto.builder()
                .id(l.getId())
                .tenantId(l.getTenantId())
                .entityType(l.getEntityType())
                .entityId(l.getEntityId())
                .action(l.getAction())
                .actorUserId(l.getActorUserId())
                .actorEmail(l.getActorEmail())
                .summary(l.getSummary())
                .createdAt(l.getCreatedAt())
                .build());
    }

    public User resolveCurrentUser() {
        String email = resolvePrincipalName();
        if (email == null) return null;
        return userRepository.findByEmail(email).orElse(null);
    }

    private String resolvePrincipalName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : null;
    }

    private String toJson(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return String.valueOf(obj);
        }
    }
}
