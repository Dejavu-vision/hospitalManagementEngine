package com.curamatrix.hsm.dto.lab;

import lombok.*;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TemplateApprovalDto {
    private Long id;
    private String action;
    private Long actorUserId;
    private String actorName;
    private String comments;
    private LocalDateTime actionAt;
}
