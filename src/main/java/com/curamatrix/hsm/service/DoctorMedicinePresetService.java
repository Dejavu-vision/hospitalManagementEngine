package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.request.DoctorMedicinePresetRequest;
import com.curamatrix.hsm.dto.response.DoctorMedicinePresetResponse;
import com.curamatrix.hsm.entity.DoctorMedicinePreset;
import com.curamatrix.hsm.entity.Medicine;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.DoctorMedicinePresetRepository;
import com.curamatrix.hsm.repository.MedicineRepository;
import com.curamatrix.hsm.repository.UserRepository;
import com.curamatrix.hsm.security.SecurityAccessHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DoctorMedicinePresetService {

    private final DoctorMedicinePresetRepository presetRepository;
    private final MedicineRepository medicineRepository;
    private final UserRepository userRepository;
    private final SecurityAccessHelper accessGuard;

    private User requireCurrentUser(String email) {
        return userRepository.findByEmailIgnoreCase(email == null ? "" : email.trim())
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
    }

    @Transactional(readOnly = true)
    public List<DoctorMedicinePresetResponse> listForDoctor(String userEmail) {
        Long tenantId = accessGuard.requireTenantId();
        User doctor = requireCurrentUser(userEmail);
        return presetRepository
                .findByTenantIdAndDoctorIdOrderByPinnedDescSortOrderAscMedicineNameAsc(tenantId, doctor.getId())
                .stream()
                .map(this::toResponse)
                .toList();
    }

    /**
     * Creates a new bookmark or updates an existing one matching the same medicineId
     * (or same case-insensitive name + strength for custom medicines) for the current doctor.
     */
    @Transactional
    public DoctorMedicinePresetResponse upsertForDoctor(String userEmail, DoctorMedicinePresetRequest req) {
        Long tenantId = accessGuard.requireTenantId();
        User doctor = requireCurrentUser(userEmail);

        String cleanName = req.getMedicineName().trim();
        String cleanStrength = req.getMedicineStrength() != null ? req.getMedicineStrength().trim() : "";
        String cleanForm = (req.getMedicineForm() != null && !req.getMedicineForm().isBlank())
                ? req.getMedicineForm().trim().toUpperCase()
                : "TABLET";

        Long validatedMedId = null;
        if (req.getMedicineId() != null) {
            Medicine med = medicineRepository.findActiveByIdForTenant(req.getMedicineId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", req.getMedicineId()));
            validatedMedId = med.getId();
            if (cleanStrength.isEmpty() && med.getStrength() != null) {
                cleanStrength = med.getStrength().trim();
            }
            if ((req.getMedicineForm() == null || req.getMedicineForm().isBlank()) && med.getForm() != null) {
                cleanForm = med.getForm().trim().toUpperCase();
            }
        }

        Optional<DoctorMedicinePreset> existingOpt = Optional.empty();
        if (validatedMedId != null) {
            existingOpt = presetRepository.findFirstByTenantIdAndDoctorIdAndMedicineId(
                    tenantId, doctor.getId(), validatedMedId);
        }
        if (existingOpt.isEmpty()) {
            existingOpt = presetRepository
                    .findFirstByTenantIdAndDoctorIdAndMedicineNameIgnoreCaseAndMedicineStrengthIgnoreCase(
                            tenantId, doctor.getId(), cleanName, cleanStrength);
        }

        DoctorMedicinePreset preset = existingOpt.orElseGet(() -> {
            DoctorMedicinePreset created = DoctorMedicinePreset.builder()
                    .doctorId(doctor.getId())
                    .build();
            created.setTenantId(tenantId);
            return created;
        });

        applyFields(preset, validatedMedId, cleanName, cleanStrength, cleanForm, req);
        DoctorMedicinePreset saved = presetRepository.save(preset);
        log.info("Doctor {} saved medicine preset '{}' (id={}, medId={}, tenant={})",
                doctor.getId(), saved.getMedicineName(), saved.getId(), saved.getMedicineId(), tenantId);
        return toResponse(saved);
    }

    @Transactional
    public DoctorMedicinePresetResponse updateForDoctor(String userEmail, Long id, DoctorMedicinePresetRequest req) {
        Long tenantId = accessGuard.requireTenantId();
        User doctor = requireCurrentUser(userEmail);

        DoctorMedicinePreset preset = presetRepository.findByIdAndTenantIdAndDoctorId(id, tenantId, doctor.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Medicine bookmark", "id", id));

        Long validatedMedId = preset.getMedicineId();
        if (req.getMedicineId() != null) {
            Medicine med = medicineRepository.findActiveByIdForTenant(req.getMedicineId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", req.getMedicineId()));
            validatedMedId = med.getId();
        } else if (req.getMedicineId() == null && preset.getMedicineId() != null) {
            // Keep existing link if client omitted medicineId during edit
            validatedMedId = preset.getMedicineId();
        }

        String cleanName = req.getMedicineName().trim();
        String cleanStrength = req.getMedicineStrength() != null ? req.getMedicineStrength().trim() : "";
        String cleanForm = (req.getMedicineForm() != null && !req.getMedicineForm().isBlank())
                ? req.getMedicineForm().trim().toUpperCase()
                : (preset.getMedicineForm() != null ? preset.getMedicineForm() : "TABLET");

        applyFields(preset, validatedMedId, cleanName, cleanStrength, cleanForm, req);
        return toResponse(presetRepository.save(preset));
    }

    @Transactional
    public void deleteForDoctor(String userEmail, Long id) {
        Long tenantId = accessGuard.requireTenantId();
        User doctor = requireCurrentUser(userEmail);

        DoctorMedicinePreset preset = presetRepository.findByIdAndTenantIdAndDoctorId(id, tenantId, doctor.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Medicine bookmark", "id", id));
        presetRepository.delete(preset);
    }

    private void applyFields(DoctorMedicinePreset preset,
                             Long medicineId,
                             String name,
                             String strength,
                             String form,
                             DoctorMedicinePresetRequest req) {
        preset.setMedicineId(medicineId);
        preset.setMedicineName(name);
        preset.setMedicineStrength(strength);
        preset.setMedicineForm(form);
        preset.setAm(req.getAm());
        preset.setNoon(req.getNoon());
        preset.setPm(req.getPm());
        preset.setTiming(req.getTiming() != null ? req.getTiming().trim() : "");
        preset.setDurationDays(req.getDurationDays());
        preset.setSos(Boolean.TRUE.equals(req.getSos()));
        preset.setInstructions(req.getInstructions() != null ? req.getInstructions().trim() : "");
        if (req.getPinned() != null) {
            preset.setPinned(req.getPinned());
        } else if (preset.getPinned() == null) {
            preset.setPinned(true);
        }
        if (req.getSortOrder() != null) {
            preset.setSortOrder(req.getSortOrder());
        } else if (preset.getSortOrder() == null) {
            preset.setSortOrder(0);
        }
    }

    private DoctorMedicinePresetResponse toResponse(DoctorMedicinePreset p) {
        return DoctorMedicinePresetResponse.builder()
                .id(p.getId())
                .medicineId(p.getMedicineId())
                .isCustom(p.getMedicineId() == null)
                .medicineName(p.getMedicineName())
                .medicineStrength(p.getMedicineStrength())
                .medicineForm(p.getMedicineForm())
                .am(p.getAm())
                .noon(p.getNoon())
                .pm(p.getPm())
                .timing(p.getTiming())
                .durationDays(p.getDurationDays())
                .sos(Boolean.TRUE.equals(p.getSos()))
                .instructions(p.getInstructions())
                .pinned(Boolean.TRUE.equals(p.getPinned()))
                .sortOrder(p.getSortOrder())
                .updatedAt(p.getUpdatedAt())
                .build();
    }
}
