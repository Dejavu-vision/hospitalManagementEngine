package com.curamatrix.hsm.dto.lab;

import lombok.*;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvestigationAuditLogDto {
    private Long id;
    private Long tenantId;
    private String entityType;
    private Long entityId;
    private String action;
    private Long actorUserId;
    private String actorEmail;
    private String summary;
    private LocalDateTime createdAt;
}
