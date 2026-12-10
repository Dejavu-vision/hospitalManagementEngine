package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.RangeAgeGroup;
import com.curamatrix.hsm.enums.TemplateType;
import com.curamatrix.hsm.enums.TemplateVersionStatus;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class InvestigationTemplateService {

    private final InvestigationTemplateRepository templateRepository;
    private final TemplateVersionRepository versionRepository;
    private final TemplateParameterRepository templateParameterRepository;
    private final ReferenceRangeRepository referenceRangeRepository;
    private final TemplateApprovalRepository approvalRepository;
    private final InvestigationParameterRepository parameterRepository;
    private final ReferenceRangeResolver rangeResolver;
    private final LabAuditService auditService;

    @Transactional(readOnly = true)
    public InvestigationTemplateDto getTemplateForMaster(Long masterId) {
        return templateRepository.findByMasterInvestigationIdAndActiveTrue(masterId)
                .map(this::toTemplateDto)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public InvestigationTemplateDto getTemplateForHospital(Long hospitalInvId, Long tenantId) {
        return templateRepository.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(hospitalInvId, tenantId)
                .map(this::toTemplateDto)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public TemplateVersionDto getVersionDetail(Long versionId, Long expectedTenantId, boolean allowGlobal) {
        TemplateVersion version = versionRepository.findByIdWithParameters(versionId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateVersion", "id", versionId));
        Long tplTenant = version.getTemplate().getTenantId();
        if (tplTenant != null && expectedTenantId != null && !tplTenant.equals(expectedTenantId)) {
            throw new ResourceNotFoundException("TemplateVersion", "id", versionId);
        }
        if (tplTenant == null && !allowGlobal && expectedTenantId != null) {
            // Readable for discovery/preview when global
        }
        return toVersionDto(version, true);
    }

    @Transactional
    public TemplateVersionDto saveDraftForOwner(Long tenantId,
                                                InvestigationMaster master,
                                                HospitalInvestigation hospInv,
                                                TemplateVersionDto req) {
        InvestigationTemplate template;
        if (master != null) {
            template = templateRepository.findByMasterInvestigationIdAndActiveTrue(master.getId())
                    .orElseGet(() -> templateRepository.save(InvestigationTemplate.builder()
                            .tenantId(null)
                            .masterInvestigation(master)
                            .name(req.getTemplateName() != null && !req.getTemplateName().isBlank()
                                    ? req.getTemplateName().trim() : master.getName() + " Template")
                            .templateType(req.getTemplateType() != null ? req.getTemplateType() : TemplateType.MULTI_PARAMETER)
                            .active(true)
                            .build()));
        } else if (hospInv != null) {
            template = templateRepository.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(hospInv.getId(), tenantId)
                    .orElseGet(() -> templateRepository.save(InvestigationTemplate.builder()
                            .tenantId(tenantId)
                            .hospitalInvestigation(hospInv)
                            .name(req.getTemplateName() != null && !req.getTemplateName().isBlank()
                                    ? req.getTemplateName().trim() : hospInv.getName() + " Template")
                            .templateType(req.getTemplateType() != null ? req.getTemplateType() : TemplateType.MULTI_PARAMETER)
                            .active(true)
                            .build()));
        } else {
            throw new IllegalArgumentException("Template owner (master or hospital investigation) is required");
        }

        if (req.getTemplateName() != null && !req.getTemplateName().isBlank()) {
            template.setName(req.getTemplateName().trim());
        }
        if (req.getTemplateType() != null) {
            template.setTemplateType(req.getTemplateType());
        }
        template = templateRepository.save(template);

        User actor = auditService.resolveCurrentUser();
        TemplateVersion targetVersion = null;
        if (req.getId() != null) {
            TemplateVersion existing = versionRepository.findById(req.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("TemplateVersion", "id", req.getId()));
            if (!existing.getTemplate().getId().equals(template.getId())) {
                throw new InvalidStateTransitionException("TemplateVersion does not belong to this investigation");
            }
            if ((existing.getStatus() == TemplateVersionStatus.DRAFT
                    || existing.getStatus() == TemplateVersionStatus.AI_GENERATED
                    || existing.getStatus() == TemplateVersionStatus.UNDER_REVIEW
                    || existing.getStatus() == TemplateVersionStatus.APPROVED)
                    && !existing.isImmutableLocked()) {
                targetVersion = existing;
            }
        }

        boolean createdNewVersion = false;
        TemplateVersionStatus requestedStatus = req.getStatus() != null
                && (req.getStatus() == TemplateVersionStatus.AI_GENERATED || req.getStatus() == TemplateVersionStatus.DRAFT)
                ? req.getStatus()
                : TemplateVersionStatus.DRAFT;

        if (targetVersion == null) {
            // Existing version was PUBLISHED/ARCHIVED or none provided -> create next version
            int nextVer = Optional.ofNullable(versionRepository.findMaxVersionNumber(template.getId())).orElse(0) + 1;
            targetVersion = TemplateVersion.builder()
                    .template(template)
                    .versionNumber(nextVer)
                    .status(requestedStatus)
                    .immutableLocked(false)
                    .createdByUserId(actor != null ? actor.getId() : null)
                    .createdByName(actor != null ? actor.getFullName() : "System")
                    .sourceDocumentId(req.getSourceDocumentId())
                    .aiGenerationRequestId(req.getAiGenerationRequestId())
                    .build();
            createdNewVersion = true;
        } else {
            if (req.getSourceDocumentId() != null) targetVersion.setSourceDocumentId(req.getSourceDocumentId());
            if (req.getAiGenerationRequestId() != null) targetVersion.setAiGenerationRequestId(req.getAiGenerationRequestId());
            // Editing an approved version reverts status to UNDER_REVIEW until re-approved
            if (targetVersion.getStatus() == TemplateVersionStatus.APPROVED) {
                targetVersion.setStatus(TemplateVersionStatus.UNDER_REVIEW);
            }
        }

        targetVersion.setEffectiveDate(req.getEffectiveDate());
        targetVersion.setChangeDescription(req.getChangeDescription());
        targetVersion.setHeaderNotes(req.getHeaderNotes());
        targetVersion.setFooterNotes(req.getFooterNotes());
        targetVersion = versionRepository.save(targetVersion);

        replaceVersionParameters(targetVersion, req.getParameters(), tenantId,
                hospInv != null ? hospInv.getId() : null);

        approvalRepository.save(TemplateApproval.builder()
                .tenantId(tenantId)
                .templateVersion(targetVersion)
                .action("DRAFT_SAVED")
                .actorUserId(actor != null ? actor.getId() : null)
                .actorName(actor != null ? actor.getFullName() : "System")
                .comments(req.getChangeDescription())
                .build());

        auditService.record(tenantId, "TemplateVersion", targetVersion.getId(),
                createdNewVersion ? "CREATE_DRAFT" : "UPDATE_DRAFT",
                (createdNewVersion ? "Created draft v" : "Updated draft v") + targetVersion.getVersionNumber()
                        + " for " + template.getName(),
                null, null);

        TemplateVersion reloaded = versionRepository.findByIdWithParameters(targetVersion.getId()).orElse(targetVersion);
        return toVersionDto(reloaded, true);
    }

    @Transactional
    public TemplateVersionDto submitForReview(Long versionId, Long expectedTenantId, String comments) {
        TemplateVersion version = versionRepository.findByIdWithParameters(versionId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateVersion", "id", versionId));
        InvestigationTemplate template = version.getTemplate();
        if (!Objects.equals(template.getTenantId(), expectedTenantId)) {
            throw new ResourceNotFoundException("TemplateVersion", "id", versionId);
        }
        if (version.getStatus() == TemplateVersionStatus.PUBLISHED || version.getStatus() == TemplateVersionStatus.ARCHIVED) {
            throw new InvalidStateTransitionException("Published or archived template versions cannot be submitted for review.");
        }
        if (version.getParameters() == null || version.getParameters().isEmpty()) {
            throw new InvalidStateTransitionException("Add at least one parameter before submitting a template for clinical review.");
        }

        User actor = auditService.resolveCurrentUser();
        version.setStatus(TemplateVersionStatus.UNDER_REVIEW);
        version.setSubmittedByUserId(actor != null ? actor.getId() : null);
        version.setSubmittedByName(actor != null ? actor.getFullName() : "Lab Staff");
        version.setSubmittedAt(LocalDateTime.now());
        version = versionRepository.save(version);

        approvalRepository.save(TemplateApproval.builder()
                .tenantId(template.getTenantId())
                .templateVersion(version)
                .action("SUBMITTED_FOR_REVIEW")
                .actorUserId(actor != null ? actor.getId() : null)
                .actorName(actor != null ? actor.getFullName() : "Lab Staff")
                .comments(comments != null ? comments : "Submitted v" + version.getVersionNumber() + " for clinical verification")
                .build());

        auditService.record(template.getTenantId(), "TemplateVersion", version.getId(), "SUBMIT_REVIEW",
                "Submitted " + template.getName() + " v" + version.getVersionNumber() + " for review", null, null);

        return toVersionDto(version, true);
    }

    @Transactional
    public TemplateVersionDto approveVersion(Long versionId,
                                             Long expectedTenantId,
                                             boolean markRangesVerified,
                                             String approvalComments) {
        TemplateVersion version = versionRepository.findByIdWithParameters(versionId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateVersion", "id", versionId));
        InvestigationTemplate template = version.getTemplate();
        if (!Objects.equals(template.getTenantId(), expectedTenantId)) {
            throw new ResourceNotFoundException("TemplateVersion", "id", versionId);
        }
        if (version.getStatus() == TemplateVersionStatus.PUBLISHED || version.getStatus() == TemplateVersionStatus.ARCHIVED) {
            throw new InvalidStateTransitionException("Published or archived template versions cannot be re-approved.");
        }
        if (version.getParameters() == null || version.getParameters().isEmpty()) {
            throw new InvalidStateTransitionException("Cannot approve an empty template.");
        }

        User actor = auditService.resolveCurrentUser();
        LocalDateTime now = LocalDateTime.now();
        String verifierName = actor != null ? actor.getFullName() : "Authorized Verifier";

        List<Long> paramIds = version.getParameters().stream().map(TemplateParameter::getId).toList();
        List<ReferenceRange> ranges = paramIds.isEmpty()
                ? List.of()
                : referenceRangeRepository.findByTemplateParameterIdInAndActiveTrue(paramIds);

        List<String> unverifiedParams = new ArrayList<>();
        for (ReferenceRange rr : ranges) {
            if (!rr.isVerifiedByProfessional()) {
                if (markRangesVerified) {
                    rr.setVerifiedByProfessional(true);
                    rr.setReviewedByName(verifierName);
                    rr.setReviewedAt(now);
                    if (approvalComments != null && !approvalComments.isBlank()) {
                        rr.setVerificationNotes(approvalComments);
                    }
                    referenceRangeRepository.save(rr);
                } else {
                    unverifiedParams.add(rr.getParameterCode());
                }
            }
        }
        if (!unverifiedParams.isEmpty()) {
            throw new InvalidStateTransitionException(
                    "Unverified clinical reference ranges found for: " + String.join(", ", unverifiedParams)
                            + ". Review ranges or confirm clinical verification during approval.");
        }

        version.setStatus(TemplateVersionStatus.APPROVED);
        version.setApprovedByUserId(actor != null ? actor.getId() : null);
        version.setApprovedByName(verifierName);
        version.setApprovedAt(now);
        version = versionRepository.save(version);

        approvalRepository.save(TemplateApproval.builder()
                .tenantId(template.getTenantId())
                .templateVersion(version)
                .action("APPROVED")
                .actorUserId(actor != null ? actor.getId() : null)
                .actorName(verifierName)
                .comments(approvalComments != null ? approvalComments : "Clinically approved v" + version.getVersionNumber())
                .build());

        auditService.record(template.getTenantId(), "TemplateVersion", version.getId(), "APPROVE",
                "Clinically approved " + template.getName() + " v" + version.getVersionNumber(), null, null);

        return toVersionDto(version, true);
    }

    @Transactional
    public TemplateVersionDto publishVersion(Long versionId, Long expectedTenantId, String approvalComments) {
        TemplateVersion version = versionRepository.findByIdWithParameters(versionId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateVersion", "id", versionId));
        InvestigationTemplate template = version.getTemplate();
        if (!Objects.equals(template.getTenantId(), expectedTenantId)) {
            throw new ResourceNotFoundException("TemplateVersion", "id", versionId);
        }
        if (version.getStatus() == TemplateVersionStatus.PUBLISHED) {
            return toVersionDto(version, true);
        }
        if (version.getStatus() == TemplateVersionStatus.ARCHIVED) {
            throw new InvalidStateTransitionException("Archived template versions are immutable. Clone to a new draft first.");
        }
        if (version.getParameters() == null || version.getParameters().isEmpty()) {
            throw new InvalidStateTransitionException("Add at least one parameter before publishing a template.");
        }

        // Prevent publishing an AI_GENERATED template before clinical review/verification of unverified ranges
        List<Long> paramIds = version.getParameters().stream().map(TemplateParameter::getId).toList();
        List<ReferenceRange> ranges = paramIds.isEmpty()
                ? List.of()
                : referenceRangeRepository.findByTemplateParameterIdInAndActiveTrue(paramIds);
        List<String> unverifiedRanges = ranges.stream()
                .filter(rr -> !rr.isVerifiedByProfessional())
                .map(ReferenceRange::getParameterCode)
                .distinct()
                .toList();
        if (!unverifiedRanges.isEmpty()) {
            throw new InvalidStateTransitionException(
                    "Cannot publish while reference ranges require professional verification: "
                            + String.join(", ", unverifiedRanges));
        }

        // Archive currently published versions so only one version is active at a time
        List<TemplateVersion> allVersions = versionRepository.findByTemplateIdOrderByVersionNumberDesc(template.getId());
        for (TemplateVersion v : allVersions) {
            if (!v.getId().equals(version.getId()) && v.getStatus() == TemplateVersionStatus.PUBLISHED) {
                v.setStatus(TemplateVersionStatus.ARCHIVED);
                v.setImmutableLocked(true);
                versionRepository.save(v);
            }
        }

        User actor = auditService.resolveCurrentUser();
        LocalDateTime now = LocalDateTime.now();
        version.setStatus(TemplateVersionStatus.PUBLISHED);
        version.setImmutableLocked(true);
        if (version.getApprovedByName() == null) {
            version.setApprovedByUserId(actor != null ? actor.getId() : null);
            version.setApprovedByName(actor != null ? actor.getFullName() : "Administrator");
            version.setApprovedAt(now);
        }
        version.setPublishedAt(now);
        if (version.getEffectiveDate() == null) {
            version.setEffectiveDate(LocalDate.now());
        }
        version = versionRepository.save(version);

        template.setActiveVersionNumber(version.getVersionNumber());
        template.setActivePublishedVersionId(version.getId());
        templateRepository.save(template);

        approvalRepository.save(TemplateApproval.builder()
                .tenantId(template.getTenantId())
                .templateVersion(version)
                .action("PUBLISHED")
                .actorUserId(actor != null ? actor.getId() : null)
                .actorName(actor != null ? actor.getFullName() : "Administrator")
                .comments(approvalComments != null ? approvalComments : "Published template v" + version.getVersionNumber())
                .build());

        auditService.record(template.getTenantId(), "TemplateVersion", version.getId(), "PUBLISH",
                "Published " + template.getName() + " v" + version.getVersionNumber(), null, null);

        return toVersionDto(version, true);
    }

    @Transactional
    public TemplateVersionDto createDraftFromVersion(Long sourceVersionId, Long expectedTenantId, String changeDesc) {
        TemplateVersion source = versionRepository.findByIdWithParameters(sourceVersionId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateVersion", "id", sourceVersionId));
        InvestigationTemplate template = source.getTemplate();
        if (!Objects.equals(template.getTenantId(), expectedTenantId)) {
            throw new ResourceNotFoundException("TemplateVersion", "id", sourceVersionId);
        }

        int nextVer = Optional.ofNullable(versionRepository.findMaxVersionNumber(template.getId())).orElse(0) + 1;
        User actor = auditService.resolveCurrentUser();

        TemplateVersion draft = TemplateVersion.builder()
                .template(template)
                .versionNumber(nextVer)
                .status(TemplateVersionStatus.DRAFT)
                .effectiveDate(LocalDate.now())
                .changeDescription(changeDesc != null && !changeDesc.isBlank()
                        ? changeDesc : "Cloned from v" + source.getVersionNumber())
                .headerNotes(source.getHeaderNotes())
                .footerNotes(source.getFooterNotes())
                .createdByUserId(actor != null ? actor.getId() : null)
                .createdByName(actor != null ? actor.getFullName() : "System")
                .immutableLocked(false)
                .build();
        draft = versionRepository.save(draft);

        TemplateVersionDto sourceDto = toVersionDto(source, true);
        replaceVersionParameters(draft, sourceDto.getParameters(), expectedTenantId,
                template.getHospitalInvestigation() != null ? template.getHospitalInvestigation().getId() : null);

        auditService.record(expectedTenantId, "TemplateVersion", draft.getId(), "CLONE_VERSION",
                "Cloned v" + source.getVersionNumber() + " to draft v" + nextVer, null, null);

        return toVersionDto(versionRepository.findByIdWithParameters(draft.getId()).orElse(draft), true);
    }

    @Transactional
    public void cloneMasterTemplateToHospital(InvestigationMaster master,
                                              HospitalInvestigation hospInv,
                                              Long tenantId,
                                              boolean copyRanges) {
        Optional<InvestigationTemplate> masterTplOpt =
                templateRepository.findByMasterInvestigationIdAndActiveTrue(master.getId());
        if (masterTplOpt.isEmpty()) return;

        InvestigationTemplate masterTpl = masterTplOpt.get();
        Optional<TemplateVersion> sourceVerOpt = masterTpl.getActivePublishedVersionId() != null
                ? versionRepository.findByIdWithParameters(masterTpl.getActivePublishedVersionId())
                : versionRepository.findByTemplateIdOrderByVersionNumberDesc(masterTpl.getId()).stream().findFirst();
        if (sourceVerOpt.isEmpty()) return;

        TemplateVersion sourceVer = versionRepository.findByIdWithParameters(sourceVerOpt.get().getId()).orElse(sourceVerOpt.get());
        TemplateVersionDto sourceDto = toVersionDto(sourceVer, true);
        if (!copyRanges && sourceDto.getParameters() != null) {
            sourceDto.getParameters().forEach(p -> p.setReferenceRanges(List.of()));
        }

        InvestigationTemplate hospTpl = templateRepository.save(InvestigationTemplate.builder()
                .tenantId(tenantId)
                .hospitalInvestigation(hospInv)
                .name(hospInv.getName() + " Template")
                .templateType(masterTpl.getTemplateType())
                .active(true)
                .build());

        User actor = auditService.resolveCurrentUser();
        LocalDateTime now = LocalDateTime.now();
        TemplateVersion v1 = versionRepository.save(TemplateVersion.builder()
                .template(hospTpl)
                .versionNumber(1)
                .status(TemplateVersionStatus.PUBLISHED)
                .effectiveDate(LocalDate.now())
                .changeDescription("Adopted from Central Master " + master.getCode() + " v" + sourceVer.getVersionNumber())
                .headerNotes(sourceVer.getHeaderNotes())
                .footerNotes(sourceVer.getFooterNotes())
                .createdByUserId(actor != null ? actor.getId() : null)
                .createdByName(actor != null ? actor.getFullName() : "System")
                .approvedByUserId(actor != null ? actor.getId() : null)
                .approvedByName(actor != null ? actor.getFullName() : "System")
                .approvedAt(now)
                .publishedAt(now)
                .immutableLocked(true)
                .build());

        replaceVersionParameters(v1, sourceDto.getParameters(), tenantId, hospInv.getId());

        hospTpl.setActiveVersionNumber(1);
        hospTpl.setActivePublishedVersionId(v1.getId());
        templateRepository.save(hospTpl);
    }

    @Transactional
    public ReferenceRangeDto saveHospitalRange(Long tenantId, Long hospInvId, Long rangeId, ReferenceRangeDto req) {
        ReferenceRange rr;
        if (rangeId != null) {
            rr = referenceRangeRepository.findById(rangeId)
                    .filter(r -> Objects.equals(r.getTenantId(), tenantId))
                    .orElseThrow(() -> new ResourceNotFoundException("ReferenceRange", "id", rangeId));
        } else {
            rr = ReferenceRange.builder()
                    .tenantId(tenantId)
                    .hospitalInvestigationId(hospInvId)
                    .build();
        }
        if (req.getTemplateParameterId() != null) {
            TemplateParameter tp = templateParameterRepository.findById(req.getTemplateParameterId())
                    .orElseThrow(() -> new ResourceNotFoundException("TemplateParameter", "id", req.getTemplateParameterId()));
            rr.setTemplateParameter(tp);
            if (req.getParameterCode() == null) {
                rr.setParameterCode(tp.getParameterCode());
            }
        }
        if (req.getParameterCode() != null) {
            rr.setParameterCode(req.getParameterCode().trim().toUpperCase());
        }
        rr.setGender(req.getGender());
        rr.setAgeGroup(req.getAgeGroup() != null ? req.getAgeGroup() : RangeAgeGroup.ALL);
        rr.setAgeMinDays(req.getAgeMinDays());
        rr.setAgeMaxDays(req.getAgeMaxDays());
        rr.setMethodName(req.getMethodName());
        rr.setUnit(req.getUnit());
        rr.setLowValue(req.getLowValue());
        rr.setHighValue(req.getHighValue());
        rr.setCriticalLow(req.getCriticalLow());
        rr.setCriticalHigh(req.getCriticalHigh());
        rr.setQualitativeNormal(req.getQualitativeNormal());
        rr.setDisplayText(req.getDisplayText());
        rr.setDemoDefault(req.isDemoDefault());
        rr.setProvenance(req.getProvenance() != null ? req.getProvenance() : com.curamatrix.hsm.enums.TemplateProvenance.MANUAL);
        rr.setSourceReference(req.getSourceReference());
        rr.setVerifiedByProfessional(req.getProvenance() == null
                || req.getProvenance() == com.curamatrix.hsm.enums.TemplateProvenance.MANUAL
                ? true : req.isVerifiedByProfessional());
        rr.setVerificationNotes(req.getVerificationNotes());
        rr.setReviewedByName(req.getReviewedByName());
        if (req.getReviewedByName() != null && !req.getReviewedByName().isBlank() && rr.getReviewedAt() == null) {
            rr.setReviewedAt(LocalDateTime.now());
            rr.setVerifiedByProfessional(true);
        }
        rr.setActive(req.isActive());

        ReferenceRange saved = referenceRangeRepository.save(rr);
        auditService.record(tenantId, "ReferenceRange", saved.getId(), rangeId == null ? "CREATE" : "UPDATE",
                "Saved reference range for parameter " + saved.getParameterCode(), null, null);
        return toRangeDto(saved);
    }

    @Transactional(readOnly = true)
    public List<ReferenceRangeDto> listHospitalRanges(Long tenantId, Long hospInvId) {
        return referenceRangeRepository
                .findByHospitalInvestigationIdAndTenantIdAndActiveTrueOrderByParameterCodeAscIdAsc(hospInvId, tenantId)
                .stream().map(this::toRangeDto).toList();
    }

    @Transactional(readOnly = true)
    public ResolvedRangeResponse evaluateForContext(Long templateParameterId,
                                                    Long hospitalInvestigationId,
                                                    Long tenantId,
                                                    Gender gender,
                                                    Integer ageDays,
                                                    String methodName,
                                                    String rawValue) {
        TemplateParameter param = templateParameterRepository.findById(templateParameterId)
                .orElseThrow(() -> new ResourceNotFoundException("TemplateParameter", "id", templateParameterId));
        List<ReferenceRange> candidates = new ArrayList<>();
        if (hospitalInvestigationId != null && tenantId != null) {
            candidates.addAll(referenceRangeRepository.findByHospitalInvestigationIdAndTenantIdAndParameterCodeAndActiveTrue(
                    hospitalInvestigationId, tenantId, param.getParameterCode()));
        }
        candidates.addAll(referenceRangeRepository.findByTemplateParameterIdAndActiveTrueOrderByIdAsc(param.getId()));
        return rangeResolver.evaluate(param, candidates, gender, ageDays, methodName, rawValue);
    }

    private void replaceVersionParameters(TemplateVersion version,
                                          List<TemplateParameterDto> paramDtos,
                                          Long tenantId,
                                          Long hospInvId) {
        version.getParameters().clear();
        versionRepository.saveAndFlush(version);

        if (paramDtos == null) return;
        int order = 0;
        for (TemplateParameterDto dto : paramDtos) {
            order++;
            String code = dto.getParameterCode() != null
                    ? dto.getParameterCode().trim().toUpperCase().replace(" ", "_")
                    : "PARAM_" + order;

            InvestigationParameter libParam = null;
            if (dto.getParameterId() != null) {
                libParam = parameterRepository.findById(dto.getParameterId()).orElse(null);
            }

            TemplateParameter tp = TemplateParameter.builder()
                    .templateVersion(version)
                    .parameter(libParam)
                    .parameterCode(code)
                    .parameterName(dto.getParameterName().trim())
                    .description(dto.getDescription())
                    .resultType(dto.getResultType() != null ? dto.getResultType() : ParameterResultType.NUMERIC)
                    .unit(dto.getUnit())
                    .decimalPrecision(dto.getDecimalPrecision() != null ? dto.getDecimalPrecision() : 2)
                    .minPermitted(dto.getMinPermitted())
                    .maxPermitted(dto.getMaxPermitted())
                    .criticalLow(dto.getCriticalLow())
                    .criticalHigh(dto.getCriticalHigh())
                    .mandatory(dto.isMandatory())
                    .reportVisible(dto.isReportVisible())
                    .displayOrder(dto.getDisplayOrder() != null ? dto.getDisplayOrder() : order)
                    .defaultValue(dto.getDefaultValue())
                    .interpretationInstructions(dto.getInterpretationInstructions())
                    .calculationFormula(dto.getCalculationFormula())
                    .structureConfigJson(dto.getStructureConfigJson())
                    .sectionGroup(dto.getSectionGroup())
                    .provenance(dto.getProvenance() != null ? dto.getProvenance() : com.curamatrix.hsm.enums.TemplateProvenance.MANUAL)
                    .sourceReference(dto.getSourceReference())
                    .extractionWarning(dto.getExtractionWarning())
                    .build();

            if (dto.getOptions() != null) {
                int optOrder = 0;
                for (ParameterOptionDto oDto : dto.getOptions()) {
                    optOrder++;
                    if (oDto.getOptionLabel() == null && oDto.getOptionValue() == null) continue;
                    String val = oDto.getOptionValue() != null ? oDto.getOptionValue().trim() : oDto.getOptionLabel().trim();
                    String lbl = oDto.getOptionLabel() != null ? oDto.getOptionLabel().trim() : val;
                    tp.getOptions().add(ParameterOption.builder()
                            .templateParameter(tp)
                            .optionValue(val)
                            .optionLabel(lbl)
                            .abnormal(oDto.isAbnormal())
                            .displayOrder(oDto.getDisplayOrder() != null ? oDto.getDisplayOrder() : optOrder)
                            .defaultSelected(oDto.isDefaultSelected())
                            .build());
                }
            }

            if (dto.getReferenceRanges() != null) {
                for (ReferenceRangeDto rDto : dto.getReferenceRanges()) {
                    tp.getReferenceRanges().add(ReferenceRange.builder()
                            .tenantId(tenantId)
                            .templateParameter(tp)
                            .hospitalInvestigationId(hospInvId)
                            .parameterCode(code)
                            .gender(rDto.getGender())
                            .ageGroup(rDto.getAgeGroup() != null ? rDto.getAgeGroup() : RangeAgeGroup.ALL)
                            .ageMinDays(rDto.getAgeMinDays())
                            .ageMaxDays(rDto.getAgeMaxDays())
                            .methodName(rDto.getMethodName())
                            .unit(rDto.getUnit() != null ? rDto.getUnit() : tp.getUnit())
                            .lowValue(rDto.getLowValue())
                            .highValue(rDto.getHighValue())
                            .criticalLow(rDto.getCriticalLow())
                            .criticalHigh(rDto.getCriticalHigh())
                            .qualitativeNormal(rDto.getQualitativeNormal())
                            .displayText(rDto.getDisplayText())
                            .demoDefault(rDto.isDemoDefault())
                            .provenance(rDto.getProvenance() != null ? rDto.getProvenance() : com.curamatrix.hsm.enums.TemplateProvenance.MANUAL)
                            .sourceReference(rDto.getSourceReference())
                            .verifiedByProfessional(rDto.getProvenance() == com.curamatrix.hsm.enums.TemplateProvenance.AI_SUGGESTED
                                    ? rDto.isVerifiedByProfessional()
                                    : (rDto.getProvenance() == com.curamatrix.hsm.enums.TemplateProvenance.DOCUMENT_EXTRACTED
                                        ? rDto.isVerifiedByProfessional()
                                        : true))
                            .verificationNotes(rDto.getVerificationNotes())
                            .reviewedByName(rDto.getReviewedByName())
                            .reviewedAt(rDto.getReviewedAt())
                            .active(true)
                            .build());
                }
            }

            tp = templateParameterRepository.save(tp);
            version.getParameters().add(tp);
        }
    }

    public InvestigationTemplateDto toTemplateDto(InvestigationTemplate t) {
        if (t == null) return null;
        List<TemplateVersion> versions = versionRepository.findByTemplateIdOrderByVersionNumberDesc(t.getId());
        TemplateVersion activeVer = null;
        if (t.getActivePublishedVersionId() != null) {
            activeVer = versions.stream()
                    .filter(v -> v.getId().equals(t.getActivePublishedVersionId()))
                    .findFirst().orElse(null);
        }
        if (activeVer == null && !versions.isEmpty()) {
            activeVer = versions.get(0);
        }

        TemplateVersionDto activeDto = activeVer != null ? toVersionDto(
                versionRepository.findByIdWithParameters(activeVer.getId()).orElse(activeVer), true) : null;

        List<TemplateVersionDto> summaryList = versions.stream()
                .map(v -> toVersionDto(v, false))
                .toList();

        return InvestigationTemplateDto.builder()
                .id(t.getId())
                .tenantId(t.getTenantId())
                .masterInvestigationId(t.getMasterInvestigation() != null ? t.getMasterInvestigation().getId() : null)
                .hospitalInvestigationId(t.getHospitalInvestigation() != null ? t.getHospitalInvestigation().getId() : null)
                .name(t.getName())
                .templateType(t.getTemplateType())
                .activeVersionNumber(t.getActiveVersionNumber())
                .activePublishedVersionId(t.getActivePublishedVersionId())
                .active(t.isActive())
                .activeVersion(activeDto)
                .versions(summaryList)
                .build();
    }

    public TemplateVersionDto toVersionDto(TemplateVersion v, boolean includeDetails) {
        List<TemplateParameterDto> paramDtos = List.of();
        List<TemplateApprovalDto> approvalDtos = List.of();

        if (includeDetails) {
            List<TemplateParameter> params = templateParameterRepository.findByVersionWithOptions(v.getId());
            List<Long> paramIds = params.stream().map(TemplateParameter::getId).toList();
            Map<Long, List<ReferenceRange>> rangesByParam = paramIds.isEmpty()
                    ? Collections.emptyMap()
                    : referenceRangeRepository.findByTemplateParameterIdInAndActiveTrue(paramIds).stream()
                            .collect(Collectors.groupingBy(r -> r.getTemplateParameter().getId()));

            paramDtos = params.stream().map(p -> TemplateParameterDto.builder()
                    .id(p.getId())
                    .parameterId(p.getParameter() != null ? p.getParameter().getId() : null)
                    .parameterCode(p.getParameterCode())
                    .parameterName(p.getParameterName())
                    .description(p.getDescription())
                    .resultType(p.getResultType())
                    .unit(p.getUnit())
                    .decimalPrecision(p.getDecimalPrecision())
                    .minPermitted(p.getMinPermitted())
                    .maxPermitted(p.getMaxPermitted())
                    .criticalLow(p.getCriticalLow())
                    .criticalHigh(p.getCriticalHigh())
                    .mandatory(p.isMandatory())
                    .reportVisible(p.isReportVisible())
                    .displayOrder(p.getDisplayOrder())
                    .defaultValue(p.getDefaultValue())
                    .interpretationInstructions(p.getInterpretationInstructions())
                    .calculationFormula(p.getCalculationFormula())
                    .structureConfigJson(p.getStructureConfigJson())
                    .sectionGroup(p.getSectionGroup())
                    .provenance(p.getProvenance())
                    .sourceReference(p.getSourceReference())
                    .extractionWarning(p.getExtractionWarning())
                    .options(p.getOptions().stream().map(o -> ParameterOptionDto.builder()
                            .id(o.getId())
                            .optionValue(o.getOptionValue())
                            .optionLabel(o.getOptionLabel())
                            .abnormal(o.isAbnormal())
                            .displayOrder(o.getDisplayOrder())
                            .defaultSelected(o.isDefaultSelected())
                            .build()).toList())
                    .referenceRanges(rangesByParam.getOrDefault(p.getId(), List.of()).stream()
                            .map(this::toRangeDto).toList())
                    .build()).toList();

            approvalDtos = approvalRepository.findByTemplateVersionIdOrderByActionAtDesc(v.getId()).stream()
                    .map(a -> TemplateApprovalDto.builder()
                            .id(a.getId())
                            .action(a.getAction())
                            .actorUserId(a.getActorUserId())
                            .actorName(a.getActorName())
                            .comments(a.getComments())
                            .actionAt(a.getActionAt())
                            .build()).toList();
        }

        return TemplateVersionDto.builder()
                .id(v.getId())
                .templateId(v.getTemplate().getId())
                .templateName(v.getTemplate().getName())
                .templateType(v.getTemplate().getTemplateType())
                .versionNumber(v.getVersionNumber())
                .status(v.getStatus())
                .effectiveDate(v.getEffectiveDate())
                .changeDescription(v.getChangeDescription())
                .headerNotes(v.getHeaderNotes())
                .footerNotes(v.getFooterNotes())
                .createdByUserId(v.getCreatedByUserId())
                .createdByName(v.getCreatedByName())
                .submittedByUserId(v.getSubmittedByUserId())
                .submittedByName(v.getSubmittedByName())
                .submittedAt(v.getSubmittedAt())
                .approvedByUserId(v.getApprovedByUserId())
                .approvedByName(v.getApprovedByName())
                .approvedAt(v.getApprovedAt())
                .publishedAt(v.getPublishedAt())
                .sourceDocumentId(v.getSourceDocumentId())
                .aiGenerationRequestId(v.getAiGenerationRequestId())
                .immutableLocked(v.isImmutableLocked())
                .createdAt(v.getCreatedAt())
                .updatedAt(v.getUpdatedAt())
                .parameters(paramDtos)
                .approvals(approvalDtos)
                .build();
    }

    public ReferenceRangeDto toRangeDto(ReferenceRange r) {
        return ReferenceRangeDto.builder()
                .id(r.getId())
                .tenantId(r.getTenantId())
                .templateParameterId(r.getTemplateParameter() != null ? r.getTemplateParameter().getId() : null)
                .hospitalInvestigationId(r.getHospitalInvestigationId())
                .parameterCode(r.getParameterCode())
                .gender(r.getGender())
                .ageGroup(r.getAgeGroup())
                .ageMinDays(r.getAgeMinDays())
                .ageMaxDays(r.getAgeMaxDays())
                .methodName(r.getMethodName())
                .unit(r.getUnit())
                .lowValue(r.getLowValue())
                .highValue(r.getHighValue())
                .criticalLow(r.getCriticalLow())
                .criticalHigh(r.getCriticalHigh())
                .qualitativeNormal(r.getQualitativeNormal())
                .displayText(r.getDisplayText())
                .demoDefault(r.isDemoDefault())
                .provenance(r.getProvenance())
                .sourceReference(r.getSourceReference())
                .verifiedByProfessional(r.isVerifiedByProfessional())
                .verificationNotes(r.getVerificationNotes())
                .reviewedByName(r.getReviewedByName())
                .reviewedAt(r.getReviewedAt())
                .active(r.isActive())
                .build();
    }
}
