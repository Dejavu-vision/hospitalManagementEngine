package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.request.PrescriptionBatchRequest;
import com.curamatrix.hsm.dto.response.PrescriptionResponse;
import com.curamatrix.hsm.entity.Diagnosis;
import com.curamatrix.hsm.entity.Medicine;
import com.curamatrix.hsm.entity.Prescription;
import com.curamatrix.hsm.repository.DiagnosisRepository;
import com.curamatrix.hsm.repository.MedicineRepository;
import com.curamatrix.hsm.repository.PrescriptionRepository;
import com.curamatrix.hsm.security.SecurityAccessHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.curamatrix.hsm.exception.ResourceNotFoundException;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PrescriptionService {

    private final PrescriptionRepository prescriptionRepository;
    private final DiagnosisRepository diagnosisRepository;
    private final MedicineRepository medicineRepository;
    private final SecurityAccessHelper accessGuard;

    @Transactional
    public List<PrescriptionResponse> addPrescriptions(PrescriptionBatchRequest request) {
        Diagnosis diagnosis = diagnosisRepository.findById(request.getDiagnosisId())
                .orElseThrow(() -> new ResourceNotFoundException("Diagnosis", "id", request.getDiagnosisId()));
        accessGuard.verifySameTenant(diagnosis.getAppointment().getTenantId(), "diagnosis");

        List<Prescription> prescriptions = request.getPrescriptions().stream()
                .map(item -> {
                    Medicine medicine = null;
                    String customName = null;
                    String customStrength = null;
                    String customForm = null;
                    if (item.getMedicineId() != null && item.getMedicineId() > 0) {
                        medicine = medicineRepository.findById(item.getMedicineId())
                                .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", item.getMedicineId()));
                    } else if (item.getCustomMedicineName() != null && !item.getCustomMedicineName().isBlank()) {
                        customName = item.getCustomMedicineName().trim();
                        customStrength = item.getCustomMedicineStrength() != null && !item.getCustomMedicineStrength().isBlank()
                                ? item.getCustomMedicineStrength().trim() : null;
                        customForm = item.getCustomMedicineForm() != null && !item.getCustomMedicineForm().isBlank()
                                ? item.getCustomMedicineForm().trim().toUpperCase() : "TABLET";
                    } else {
                        throw new IllegalArgumentException("Either medicineId or customMedicineName is required.");
                    }

                    return Prescription.builder()
                            .diagnosis(diagnosis)
                            .medicine(medicine)
                            .customMedicineName(customName)
                            .customMedicineStrength(customStrength)
                            .customMedicineForm(customForm)
                            .dosage(item.getDosage())
                            .frequency(item.getFrequency())
                            .durationDays(item.getDurationDays())
                            .instructions(item.getInstructions())
                            .build();
                })
                .collect(Collectors.toList());

        prescriptions = prescriptionRepository.saveAll(prescriptions);
        log.info("Added {} prescriptions for diagnosis: {}", prescriptions.size(), request.getDiagnosisId());

        return prescriptions.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    public List<PrescriptionResponse> getPrescriptionsByDiagnosisId(Long diagnosisId) {
        Diagnosis diagnosis = diagnosisRepository.findById(diagnosisId)
                .orElseThrow(() -> new ResourceNotFoundException("Diagnosis", "id", diagnosisId));
        accessGuard.verifySameTenant(diagnosis.getAppointment().getTenantId(), "diagnosis");
        return prescriptionRepository.findByDiagnosisId(diagnosisId).stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    private PrescriptionResponse mapToResponse(Prescription prescription) {
        Medicine med = prescription.getMedicine();
        boolean isCustom = med == null;
        return PrescriptionResponse.builder()
                .id(prescription.getId())
                .medicineId(med != null ? med.getId() : null)
                .medicineName(med != null ? med.getName() : prescription.getCustomMedicineName())
                .medicineStrength(med != null ? med.getStrength() : prescription.getCustomMedicineStrength())
                .medicineForm(med != null ? med.getForm() : prescription.getCustomMedicineForm())
                .isCustom(isCustom)
                .dosage(prescription.getDosage())
                .frequency(prescription.getFrequency())
                .durationDays(prescription.getDurationDays())
                .instructions(prescription.getInstructions())
                .build();
    }
}
