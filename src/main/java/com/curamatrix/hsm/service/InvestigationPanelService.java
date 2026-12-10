package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.InvestigationPanelDto;
import com.curamatrix.hsm.dto.lab.PanelItemDto;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class InvestigationPanelService {

    private final InvestigationPanelRepository panelRepository;
    private final InvestigationMasterRepository masterRepository;
    private final HospitalInvestigationRepository hospInvRepository;
    private final LabAuditService auditService;

    @Transactional(readOnly = true)
    public InvestigationPanelDto getMasterPanel(Long masterId) {
        return panelRepository.findByMasterInvestigationIdWithItems(masterId)
                .map(this::toDto)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public InvestigationPanelDto getHospitalPanel(Long hospInvId, Long tenantId) {
        return panelRepository.findByHospitalInvestigationIdWithItems(hospInvId, tenantId)
                .map(this::toDto)
                .orElse(null);
    }

    @Transactional
    public InvestigationPanelDto saveMasterPanel(Long masterId, InvestigationPanelDto req) {
        InvestigationMaster master = masterRepository.findById(masterId)
                .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "id", masterId));

        InvestigationPanel panel = panelRepository.findByMasterInvestigationId(masterId)
                .orElseGet(() -> InvestigationPanel.builder()
                        .tenantId(null)
                        .masterInvestigation(master)
                        .code(master.getCode())
                        .name(master.getName())
                        .build());

        panel.setName(req.getName() != null ? req.getName().trim() : master.getName());
        panel.setDescription(req.getDescription());
        panel.setAllowIndividualOrder(req.isAllowIndividualOrder());
        panel.setActive(true);
        panel.getItems().clear();

        if (req.getItems() != null) {
            int order = 0;
            for (PanelItemDto itemDto : req.getItems()) {
                order++;
                if (itemDto.getChildMasterInvestigationId() == null) continue;
                InvestigationMaster child = masterRepository.findById(itemDto.getChildMasterInvestigationId())
                        .orElseThrow(() -> new ResourceNotFoundException("InvestigationMaster", "childId", itemDto.getChildMasterInvestigationId()));
                panel.getItems().add(PanelItem.builder()
                        .panel(panel)
                        .childMasterInvestigation(child)
                        .displayOrder(itemDto.getDisplayOrder() != null ? itemDto.getDisplayOrder() : order)
                        .mandatoryInPanel(itemDto.isMandatoryInPanel())
                        .independentlyOrderable(itemDto.isIndependentlyOrderable())
                        .build());
            }
        }

        InvestigationPanel saved = panelRepository.save(panel);
        auditService.record(null, "InvestigationPanel", saved.getId(), "SAVE_MASTER_PANEL",
                "Saved panel composition for master " + master.getCode(), null, null);
        return toDto(saved);
    }

    @Transactional
    public InvestigationPanelDto saveHospitalPanel(Long hospInvId, Long tenantId, InvestigationPanelDto req) {
        HospitalInvestigation parent = hospInvRepository.findByIdAndTenantId(hospInvId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "id", hospInvId));

        InvestigationPanel panel = panelRepository.findByHospitalInvestigationIdAndTenantId(hospInvId, tenantId)
                .orElseGet(() -> InvestigationPanel.builder()
                        .tenantId(tenantId)
                        .hospitalInvestigation(parent)
                        .code(parent.getLocalCode())
                        .name(parent.getName())
                        .build());

        panel.setName(req.getName() != null ? req.getName().trim() : parent.getName());
        panel.setDescription(req.getDescription());
        panel.setAllowIndividualOrder(req.isAllowIndividualOrder());
        panel.setActive(true);
        panel.getItems().clear();

        if (req.getItems() != null) {
            int order = 0;
            for (PanelItemDto itemDto : req.getItems()) {
                order++;
                if (itemDto.getChildHospitalInvestigationId() == null) continue;
                HospitalInvestigation child = hospInvRepository.findByIdAndTenantId(itemDto.getChildHospitalInvestigationId(), tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("HospitalInvestigation", "childId", itemDto.getChildHospitalInvestigationId()));
                panel.getItems().add(PanelItem.builder()
                        .panel(panel)
                        .childHospitalInvestigation(child)
                        .displayOrder(itemDto.getDisplayOrder() != null ? itemDto.getDisplayOrder() : order)
                        .mandatoryInPanel(itemDto.isMandatoryInPanel())
                        .independentlyOrderable(itemDto.isIndependentlyOrderable())
                        .build());
            }
        }

        InvestigationPanel saved = panelRepository.save(panel);
        auditService.record(tenantId, "InvestigationPanel", saved.getId(), "SAVE_HOSPITAL_PANEL",
                "Saved panel composition for " + parent.getLocalCode(), null, null);
        return toDto(saved);
    }

    public InvestigationPanelDto toDto(InvestigationPanel panel) {
        if (panel == null) return null;
        List<PanelItemDto> items = panel.getItems().stream().map(i -> {
            HospitalInvestigation chH = i.getChildHospitalInvestigation();
            InvestigationMaster chM = i.getChildMasterInvestigation();
            return PanelItemDto.builder()
                    .id(i.getId())
                    .childMasterInvestigationId(chM != null ? chM.getId() : null)
                    .childHospitalInvestigationId(chH != null ? chH.getId() : null)
                    .childLabServiceId(chH != null && chH.getLabService() != null ? chH.getLabService().getId() : null)
                    .code(chH != null ? chH.getLocalCode() : (chM != null ? chM.getCode() : null))
                    .name(chH != null ? chH.getName() : (chM != null ? chM.getName() : null))
                    .sampleType(chH != null ? chH.getSampleType() : (chM != null ? chM.getSampleType() : null))
                    .displayOrder(i.getDisplayOrder())
                    .mandatoryInPanel(i.isMandatoryInPanel())
                    .independentlyOrderable(i.isIndependentlyOrderable())
                    .build();
        }).toList();

        return InvestigationPanelDto.builder()
                .id(panel.getId())
                .masterInvestigationId(panel.getMasterInvestigation() != null ? panel.getMasterInvestigation().getId() : null)
                .hospitalInvestigationId(panel.getHospitalInvestigation() != null ? panel.getHospitalInvestigation().getId() : null)
                .code(panel.getCode())
                .name(panel.getName())
                .description(panel.getDescription())
                .allowIndividualOrder(panel.isAllowIndividualOrder())
                .items(items)
                .build();
    }
}
