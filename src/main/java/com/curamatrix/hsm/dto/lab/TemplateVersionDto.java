package com.curamatrix.hsm.dto.lab;

import com.curamatrix.hsm.enums.TemplateType;
import com.curamatrix.hsm.enums.TemplateVersionStatus;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TemplateVersionDto {
    private Long id;
    private Long templateId;
    private String templateName;
    private TemplateType templateType;
    private Integer versionNumber;
    private TemplateVersionStatus status;
    private LocalDate effectiveDate;
    private String changeDescription;
    private String headerNotes;
    private String footerNotes;
    private Long createdByUserId;
    private String createdByName;
    private Long submittedByUserId;
    private String submittedByName;
    private LocalDateTime submittedAt;
    private Long approvedByUserId;
    private String approvedByName;
    private LocalDateTime approvedAt;
    private LocalDateTime publishedAt;
    private Long sourceDocumentId;
    private Long aiGenerationRequestId;
    private boolean immutableLocked;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<TemplateParameterDto> parameters;
    private List<TemplateApprovalDto> approvals;
}
