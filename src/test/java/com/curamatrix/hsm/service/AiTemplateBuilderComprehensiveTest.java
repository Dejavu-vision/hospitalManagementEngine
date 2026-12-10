package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.AiTemplateDtos.*;
import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.*;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class AiTemplateBuilderComprehensiveTest {

    private InvestigationTemplateRepository templateRepo;
    private TemplateVersionRepository versionRepo;
    private TemplateParameterRepository paramRepo;
    private ReferenceRangeRepository rangeRepo;
    private TemplateApprovalRepository approvalRepo;
    private InvestigationParameterRepository libParamRepo;
    private LabAuditService auditService;
    private ReferenceRangeResolver rangeResolver;
    private InvestigationTemplateService templateService;

    private AiTemplateGenerationRequestRepository aiReqRepo;
    private AiTemplateGenerationResultRepository aiResRepo;
    private InvestigationMasterRepository masterRepo;
    private HospitalInvestigationRepository hospInvRepo;
    private TemplateSourceDocumentRepository docRepo;
    private TemplateDocumentService docService;
    private TemplateDocumentExtractor docExtractor;
    private AiTemplateValidator validator;
    private AiTemplateGenerationService aiService;
    private ObjectMapper objectMapper;

    private final AtomicLong seq = new AtomicLong(100);
    private final Map<Long, InvestigationTemplate> tplStore = new HashMap<>();
    private final Map<Long, TemplateVersion> verStore = new HashMap<>();
    private final Map<Long, List<TemplateParameter>> paramStore = new HashMap<>();
    private final Map<Long, List<ReferenceRange>> rangeStore = new HashMap<>();
    private final Map<Long, TemplateSourceDocument> docStore = new HashMap<>();
    private final Map<Long, AiTemplateGenerationRequest> aiReqStore = new HashMap<>();

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        templateRepo = mock(InvestigationTemplateRepository.class);
        versionRepo = mock(TemplateVersionRepository.class);
        paramRepo = mock(TemplateParameterRepository.class);
        rangeRepo = mock(ReferenceRangeRepository.class);
        approvalRepo = mock(TemplateApprovalRepository.class);
        libParamRepo = mock(InvestigationParameterRepository.class);
        auditService = mock(LabAuditService.class);
        rangeResolver = new ReferenceRangeResolver();

        when(auditService.resolveCurrentUser()).thenReturn(User.builder().id(7L).fullName("Dr. Pathologist Verifier").build());

        when(templateRepo.save(any())).thenAnswer(inv -> {
            InvestigationTemplate t = inv.getArgument(0);
            if (t.getId() == null) t.setId(seq.incrementAndGet());
            tplStore.put(t.getId(), t);
            return t;
        });
        when(versionRepo.save(any())).thenAnswer(inv -> {
            TemplateVersion v = inv.getArgument(0);
            if (v.getId() == null) v.setId(seq.incrementAndGet());
            verStore.put(v.getId(), v);
            paramStore.putIfAbsent(v.getId(), new ArrayList<>());
            return v;
        });
        when(versionRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(verStore.get(inv.getArgument(0))));
        when(versionRepo.findByIdWithParameters(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            TemplateVersion v = verStore.get(id);
            if (v != null) {
                v.setParameters(new ArrayList<>(paramStore.getOrDefault(id, List.of())));
            }
            return Optional.ofNullable(v);
        });
        when(versionRepo.findByTemplateIdOrderByVersionNumberDesc(anyLong())).thenAnswer(inv -> {
            Long tid = inv.getArgument(0);
            return verStore.values().stream()
                    .filter(v -> v.getTemplate().getId().equals(tid))
                    .sorted((a, b) -> Integer.compare(b.getVersionNumber(), a.getVersionNumber()))
                    .toList();
        });
        when(versionRepo.findMaxVersionNumber(anyLong())).thenAnswer(inv -> {
            Long tid = inv.getArgument(0);
            return verStore.values().stream()
                    .filter(v -> v.getTemplate().getId().equals(tid))
                    .mapToInt(TemplateVersion::getVersionNumber)
                    .max().orElse(0);
        });
        when(paramRepo.save(any())).thenAnswer(inv -> {
            TemplateParameter tp = inv.getArgument(0);
            if (tp.getId() == null) tp.setId(seq.incrementAndGet());
            Long vid = tp.getTemplateVersion().getId();
            paramStore.computeIfAbsent(vid, k -> new ArrayList<>());
            paramStore.get(vid).removeIf(existing -> Objects.equals(existing.getId(), tp.getId()));
            paramStore.get(vid).add(tp);
            if (tp.getReferenceRanges() != null) {
                for (ReferenceRange rr : tp.getReferenceRanges()) {
                    if (rr.getId() == null) rr.setId(seq.incrementAndGet());
                    rr.setTemplateParameter(tp);
                }
                rangeStore.put(tp.getId(), new ArrayList<>(tp.getReferenceRanges()));
            }
            return tp;
        });
        when(paramRepo.findByVersionWithOptions(anyLong())).thenAnswer(inv ->
                new ArrayList<>(paramStore.getOrDefault(inv.getArgument(0), List.of())));
        when(versionRepo.saveAndFlush(any())).thenAnswer(inv -> {
            TemplateVersion v = inv.getArgument(0);
            if (v.getParameters() == null || v.getParameters().isEmpty()) {
                paramStore.put(v.getId(), new ArrayList<>());
            }
            return v;
        });
        when(rangeRepo.findByTemplateParameterIdInAndActiveTrue(any())).thenAnswer(inv -> {
            List<Long> ids = inv.getArgument(0);
            List<ReferenceRange> out = new ArrayList<>();
            for (Long id : ids) out.addAll(rangeStore.getOrDefault(id, List.of()));
            return out;
        });
        when(rangeRepo.save(any())).thenAnswer(inv -> {
            ReferenceRange r = inv.getArgument(0);
            if (r.getId() == null) r.setId(seq.incrementAndGet());
            return r;
        });
        when(approvalRepo.findByTemplateVersionIdOrderByActionAtDesc(anyLong())).thenReturn(List.of());

        templateService = new InvestigationTemplateService(
                templateRepo, versionRepo, paramRepo, rangeRepo,
                approvalRepo, libParamRepo, rangeResolver, auditService
        );

        aiReqRepo = mock(AiTemplateGenerationRequestRepository.class);
        aiResRepo = mock(AiTemplateGenerationResultRepository.class);
        masterRepo = mock(InvestigationMasterRepository.class);
        hospInvRepo = mock(HospitalInvestigationRepository.class);
        docRepo = mock(TemplateSourceDocumentRepository.class);
        docExtractor = new TemplateDocumentExtractor();
        docService = new TemplateDocumentService(docRepo, docExtractor, auditService);
        validator = new AiTemplateValidator();

        when(docRepo.save(any())).thenAnswer(inv -> {
            TemplateSourceDocument d = inv.getArgument(0);
            if (d.getId() == null) d.setId(seq.incrementAndGet());
            docStore.put(d.getId(), d);
            return d;
        });
        when(docRepo.findByIdAndTenantId(anyLong(), anyLong())).thenAnswer(inv -> {
            TemplateSourceDocument d = docStore.get(inv.getArgument(0));
            return (d != null && Objects.equals(d.getTenantId(), inv.getArgument(1))) ? Optional.of(d) : Optional.empty();
        });
        when(aiReqRepo.save(any())).thenAnswer(inv -> {
            AiTemplateGenerationRequest r = inv.getArgument(0);
            if (r.getId() == null) r.setId(seq.incrementAndGet());
            aiReqStore.put(r.getId(), r);
            return r;
        });
        when(aiReqRepo.findByIdAndTenantId(anyLong(), anyLong())).thenAnswer(inv -> {
            AiTemplateGenerationRequest r = aiReqStore.get(inv.getArgument(0));
            return (r != null && Objects.equals(r.getTenantId(), inv.getArgument(1))) ? Optional.of(r) : Optional.empty();
        });

        aiService = new AiTemplateGenerationService(
                aiReqRepo, aiResRepo, masterRepo, hospInvRepo,
                docService, docExtractor, templateService, validator, auditService, null, objectMapper
        );
        ReflectionTestUtils.setField(aiService, "configuredProvider", "AUTO");
        ReflectionTestUtils.setField(aiService, "timeoutSeconds", 30);
    }

    private HospitalInvestigation makeHospitalInv(Long id, Long tenantId, String code, String name) {
        HospitalInvestigation hi = HospitalInvestigation.builder()
                .id(id).localCode(code).name(name).investigationType(InvestigationType.PANEL).build();
        hi.setTenantId(tenantId);
        return hi;
    }

    @Test
    void scenarios1to15_endToEndLifecycleAndSafety() {
        HospitalInvestigation hospAInv = makeHospitalInv(10L, 1L, "CBC_A", "Complete Blood Count");
        when(hospInvRepo.findByIdAndTenantId(10L, 1L)).thenReturn(Optional.of(hospAInv));
        when(templateRepo.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(10L, 1L))
                .thenAnswer(inv -> tplStore.values().stream()
                        .filter(t -> Objects.equals(t.getTenantId(), 1L) && Objects.equals(t.getHospitalInvestigation().getId(), 10L))
                        .findFirst());

        // 1. Create a CBC template manually + 7. Diverse result input types + 8. Manual reference ranges
        TemplateVersionDto manualDraft = templateService.saveDraftForOwner(1L, null, hospAInv, TemplateVersionDto.builder()
                .templateName("CBC Manual Template")
                .templateType(TemplateType.MULTI_PARAMETER)
                .parameters(List.of(
                        TemplateParameterDto.builder()
                                .parameterCode("HB").parameterName("Hemoglobin").sectionGroup("Red Cell Indices")
                                .resultType(ParameterResultType.DECIMAL).unit("g/dL").decimalPrecision(1).mandatory(true)
                                .referenceRanges(List.of(ReferenceRangeDto.builder()
                                        .gender(Gender.FEMALE).ageGroup(RangeAgeGroup.ADULT)
                                        .lowValue(new BigDecimal("12.0")).highValue(new BigDecimal("15.5"))
                                        .verifiedByProfessional(true).active(true).build()))
                                .build(),
                        TemplateParameterDto.builder()
                                .parameterCode("WBC").parameterName("Total WBC").sectionGroup("Leukocytes")
                                .resultType(ParameterResultType.WHOLE_NUMBER).unit("cells/uL").decimalPrecision(0).mandatory(true)
                                .build(),
                        TemplateParameterDto.builder()
                                .parameterCode("MORPH").parameterName("Smear Quality").sectionGroup("Microscopy")
                                .resultType(ParameterResultType.NORMAL_ABNORMAL).mandatory(false).build()
                ))
                .build());
        assertEquals(TemplateVersionStatus.DRAFT, manualDraft.getStatus());
        assertEquals(3, manualDraft.getParameters().size());

        // 9. Submit for approval -> UNDER_REVIEW
        TemplateVersionDto underReview = templateService.submitForReview(manualDraft.getId(), 1L, "Ready for MD review");
        assertEquals(TemplateVersionStatus.UNDER_REVIEW, underReview.getStatus());

        // 10. Approve and publish -> PUBLISHED & locked
        TemplateVersionDto approved = templateService.approveVersion(manualDraft.getId(), 1L, true, "Validated");
        assertEquals(TemplateVersionStatus.APPROVED, approved.getStatus());
        TemplateVersionDto v1Published = templateService.publishVersion(manualDraft.getId(), 1L, "Go live v1");
        assertEquals(TemplateVersionStatus.PUBLISHED, v1Published.getStatus());
        assertTrue(v1Published.isImmutableLocked());

        // 15. Previously ordered patient LabTest preserves v1 snapshot even when v2 is cloned & modified
        LabTest historicalOrder = LabTest.builder()
                .id(900L)
                .templateVersionId(v1Published.getId())
                .templateSnapshotJson("{\"versionNumber\":1}")
                .build();

        // 11. Clone v1 to new DRAFT v2 without altering v1
        TemplateVersionDto v2Draft = templateService.createDraftFromVersion(v1Published.getId(), 1L, "Add differential");
        assertEquals(2, v2Draft.getVersionNumber());
        assertEquals(TemplateVersionStatus.DRAFT, v2Draft.getStatus());
        assertEquals(TemplateVersionStatus.PUBLISHED, verStore.get(v1Published.getId()).getStatus());
        assertEquals(v1Published.getId(), historicalOrder.getTemplateVersionId());

        // 12. Cross-hospital isolation: Hospital B (tenantId = 2L) cannot read Hospital A's version
        assertThrows(ResourceNotFoundException.class,
                () -> templateService.getVersionDetail(v1Published.getId(), 2L, true));

        // 2. Generate a CBC template using AI -> AI_GENERATED draft with safety warnings
        HospitalInvestigation aiTarget = makeHospitalInv(11L, 1L, "CBC_AI", "Complete Blood Count");
        when(hospInvRepo.findByIdAndTenantId(11L, 1L)).thenReturn(Optional.of(aiTarget));
        when(templateRepo.findByHospitalInvestigationIdAndTenantIdAndActiveTrue(11L, 1L))
                .thenAnswer(inv -> tplStore.values().stream()
                        .filter(t -> Objects.equals(t.getTenantId(), 1L) && Objects.equals(t.getHospitalInvestigation().getId(), 11L))
                        .findFirst());

        AiTemplateGenerationResponse aiGen = aiService.generateOrExtract(1L, AiTemplateGenerateRequest.builder()
                .targetScope("HOSPITAL").targetInvestigationId(11L)
                .investigationName("Complete Blood Count (CBC)")
                .categoryName("Hematology").saveAsDraft(true).build());
        assertEquals(AiGenerationStatus.COMPLETED, aiGen.getStatus());
        assertEquals(TemplateVersionStatus.AI_GENERATED, aiGen.getSuggestedVersion().getStatus());
        assertTrue(aiGen.getSuggestedVersion().getParameters().size() >= 10);
        assertEquals(TemplateProvenance.AI_SUGGESTED, aiGen.getSuggestedVersion().getParameters().get(0).getProvenance());

        // 4 & 5. Review, modify parameter name, and reject a parameter
        List<TemplateParameterDto> reviewedParams = new ArrayList<>(aiGen.getSuggestedVersion().getParameters());
        reviewedParams.removeIf(p -> "BASO".equals(p.getParameterCode())); // Reject Basophils
        reviewedParams.get(0).setParameterName("Hemoglobin (Cyanmethemoglobin)");
        reviewedParams.get(0).setReferenceRanges(List.of(ReferenceRangeDto.builder()
                .parameterCode("HB").ageGroup(RangeAgeGroup.ADULT).lowValue(new BigDecimal("12.0")).highValue(new BigDecimal("16.0"))
                .provenance(TemplateProvenance.AI_SUGGESTED).verifiedByProfessional(false).active(true).build()));
        TemplateVersionDto editedAi = templateService.saveDraftForOwner(1L, null, aiTarget, TemplateVersionDto.builder()
                .id(aiGen.getSavedVersionId()).status(TemplateVersionStatus.AI_GENERATED)
                .templateName("CBC Reviewed").parameters(reviewedParams).build());
        assertFalse(editedAi.getParameters().stream().anyMatch(p -> "BASO".equals(p.getParameterCode())));

        // 14. Publishing with unverified AI reference ranges MUST be blocked by server-side safety guard
        assertThrows(InvalidStateTransitionException.class,
                () -> templateService.publishVersion(editedAi.getId(), 1L, "Premature publish"));

        // Approve marking ranges verified -> publish succeeds!
        templateService.approveVersion(editedAi.getId(), 1L, true, "Ranges signed off by MD");
        TemplateVersionDto publishedAi = templateService.publishVersion(editedAi.getId(), 1L, "Published reviewed AI draft");
        assertEquals(TemplateVersionStatus.PUBLISHED, publishedAi.getStatus());

        // 3. Upload sample CBC report document & extract parameters + ambiguity report
        MockMultipartFile sampleCsv = new MockMultipartFile(
                "file", "cbc_sample.txt", "text/plain",
                ("HEMATOLOGY:\n"
                        + "Hemoglobin   13.0 - 17.0 g/dL\n"
                        + "Total WBC Count   4000 - 11000 cells/uL\n"
                        + "Platelet Note Only\n").getBytes(StandardCharsets.UTF_8));
        TemplateSourceDocumentDto uploadedDoc = docService.uploadDocument(1L, sampleCsv);
        assertThrows(ResourceNotFoundException.class, () -> docService.getOwnedDocument(uploadedDoc.getId(), 2L));

        AiTemplateGenerationResponse docResp = aiService.generateOrExtract(1L, AiTemplateGenerateRequest.builder()
                .targetScope("HOSPITAL").targetInvestigationId(10L)
                .investigationName("CBC Doc Sample")
                .sourceDocumentId(uploadedDoc.getId()).saveAsDraft(false).build());
        assertEquals(AiGenerationStatus.COMPLETED, docResp.getStatus());
        assertEquals(3, docResp.getSuggestedVersion().getParameters().size());
        assertTrue(docResp.getSuggestedVersion().getParameters().stream()
                .allMatch(p -> p.getProvenance() == TemplateProvenance.DOCUMENT_EXTRACTED));
        assertFalse(docResp.getExtractedSummary().getMissingOrAmbiguousItems().isEmpty());

        // 6. AI Refinement with additional instruction preserving untouched manual HB parameter
        AiTemplateRefineResponse refineResp = aiService.refineDraft(1L, AiTemplateRefineRequest.builder()
                .targetScope("HOSPITAL").targetInvestigationId(10L)
                .instruction("Add differential count section")
                .currentDraft(v2Draft)
                .build());
        assertEquals(AiGenerationStatus.COMPLETED, refineResp.getStatus());
        assertTrue(refineResp.getChanges().stream().anyMatch(c -> "ADD".equals(c.getChangeType()) && "NEUT".equals(c.getParameterCode())));

        // 13 & 14. AI failure handling & invalid schema rejection
        ReflectionTestUtils.setField(aiService, "configuredProvider", "FAIL_SIMULATED");
        AiTemplateGenerationResponse failedResp = aiService.generateOrExtract(1L, AiTemplateGenerateRequest.builder()
                .targetScope("HOSPITAL").targetInvestigationId(10L).investigationName("Thyroid Profile").saveAsDraft(false).build());
        assertEquals(AiGenerationStatus.FAILED, failedResp.getStatus());
        assertNotNull(failedResp.getErrorMessage());

        // Retry after provider recovers succeeds
        ReflectionTestUtils.setField(aiService, "configuredProvider", "AUTO");
        AiTemplateGenerationResponse retriedResp = aiService.retryGeneration(1L, failedResp.getRequestId(), false);
        assertEquals(AiGenerationStatus.COMPLETED, retriedResp.getStatus());

        // Invalid AI draft with blank parameter name rejected cleanly by validator
        assertThrows(InvalidStateTransitionException.class, () -> validator.validateAndNormalize(
                TemplateVersionDto.builder().parameters(List.of(TemplateParameterDto.builder().parameterName("  ").build())).build(),
                TemplateProvenance.AI_SUGGESTED, "AI"));
    }

    @Test
    void oneClickAiOnboarding_populatesRbcMetadataAndUnverifiedMaleFemaleRanges() {
        // 1. Hospital tenant cannot call MASTER onboarding
        assertThrows(SecurityException.class, () -> aiService.onboardInvestigation(1L,
                AiInvestigationOnboardingRequest.builder().targetScope("MASTER").prompt("RBC").build()));

        // 2. Onboarding "RBC" fills Step 1-3 investigation metadata + template + Male/Female/Child ranges
        AiInvestigationOnboardingResponse rbcResp = aiService.onboardInvestigation(null,
                AiInvestigationOnboardingRequest.builder().targetScope("MASTER").prompt("RBC").build());
        assertEquals(AiGenerationStatus.COMPLETED, rbcResp.getStatus());
        assertNotNull(rbcResp.getSuggestedInvestigation());
        assertEquals("RBC_COUNT", rbcResp.getSuggestedInvestigation().getCode());
        assertEquals("Whole Blood (EDTA)", rbcResp.getSuggestedInvestigation().getSampleType());
        assertNotNull(rbcResp.getSuggestedTemplate());
        assertEquals(TemplateVersionStatus.AI_GENERATED, rbcResp.getSuggestedTemplate().getStatus());
        assertFalse(rbcResp.getSuggestedTemplate().getParameters().isEmpty());

        TemplateParameterDto rbcParam = rbcResp.getSuggestedTemplate().getParameters().get(0);
        assertEquals("10^6/uL", rbcParam.getUnit());
        assertTrue(rbcParam.getReferenceRanges().stream().anyMatch(r -> r.getGender() == Gender.MALE));
        assertTrue(rbcParam.getReferenceRanges().stream().anyMatch(r -> r.getGender() == Gender.FEMALE));
        assertTrue(rbcParam.getReferenceRanges().stream().allMatch(r -> !r.isVerifiedByProfessional()));
    }
}
