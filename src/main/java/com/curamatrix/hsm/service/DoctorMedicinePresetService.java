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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class DoctorMedicinePresetService {

    private static final Set<String> ALLOWED_ITEM_TYPES = Set.of(
            "MEDICINE",
            "EXERCISE",
            "YOUTUBE_VIDEO",
            "PATIENT_INSTRUCTION",
            "FOLLOWUP_CARE_PLAN",
            "CUSTOM"
    );

    private static final Set<String> ALLOWED_VISIBILITIES = Set.of("PRIVATE", "HOSPITAL");

    private final DoctorMedicinePresetRepository presetRepository;
    private final MedicineRepository medicineRepository;
    private final UserRepository userRepository;
    private final SecurityAccessHelper accessGuard;
    private final ObjectMapper objectMapper;

    private User requireCurrentUser(String email) {
        return userRepository.findByEmailIgnoreCase(email == null ? "" : email.trim())
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
    }

    private boolean isAdmin(User user) {
        if (user == null || user.getRoles() == null) return false;
        return user.getRoles().stream().anyMatch(r -> {
            String n = r != null && r.getName() != null ? r.getName().name().toUpperCase(Locale.ROOT) : "";
            return n.equals("ROLE_ADMIN") || n.equals("ADMIN") || n.equals("ROLE_SUPER_ADMIN") || n.equals("SUPER_ADMIN");
        });
    }

    private String normalizeItemType(String raw) {
        if (raw == null || raw.isBlank()) return "MEDICINE";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_ITEM_TYPES.contains(upper)) {
            throw new IllegalArgumentException("Unsupported Quick Pick item type: " + raw);
        }
        return upper;
    }

    private String normalizeVisibility(String raw) {
        if (raw == null || raw.isBlank()) return "PRIVATE";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_VISIBILITIES.contains(upper)) {
            throw new IllegalArgumentException("Visibility must be PRIVATE or HOSPITAL.");
        }
        return upper;
    }

    private String normalizeAndValidateDetailsJson(String rawJson, String itemType) {
        if (rawJson == null || rawJson.isBlank()) return null;
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            if (!node.isObject()) {
                throw new IllegalArgumentException("detailsJson must be a JSON object.");
            }
            // Safely validate YouTube URLs when provided
            String yt = node.path("youtubeUrl").asText("").trim();
            if (!yt.isEmpty()) {
                validateYoutubeUrl(yt);
            }
            String videoUrl = node.path("videoUrl").asText("").trim();
            if (!videoUrl.isEmpty() && ("EXERCISE".equals(itemType) || "YOUTUBE_VIDEO".equals(itemType))) {
                validateSafeHttpUrl(videoUrl);
            }
            String linkUrl = node.path("linkUrl").asText("").trim();
            if (!linkUrl.isEmpty()) {
                validateSafeHttpUrl(linkUrl);
            }
            return objectMapper.writeValueAsString(node);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JSON format in detailsJson.");
        }
    }

    private void validateYoutubeUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid YouTube URL.");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
        boolean schemeOk = "https".equals(scheme) || "http".equals(scheme);
        boolean hostOk = host.equals("youtube.com") || host.endsWith(".youtube.com") || host.equals("youtu.be");
        if (!schemeOk || !hostOk) {
            throw new IllegalArgumentException("Please enter a valid YouTube URL (youtube.com or youtu.be).");
        }
    }

    private void validateSafeHttpUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid URL format.");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new IllegalArgumentException("Only http:// or https:// URLs are allowed.");
        }
    }

    @Transactional(readOnly = true)
    public List<DoctorMedicinePresetResponse> listForDoctor(String userEmail) {
        return listForDoctor(userEmail, null, null, null, null, false);
    }

    @Transactional(readOnly = true)
    public List<DoctorMedicinePresetResponse> listForDoctor(
            String userEmail,
            String typeFilter,
            String scopeFilter,
            String categoryFilter,
            String query,
            boolean pinnedOnly) {
        Long tenantId = accessGuard.requireTenantId();
        User current = requireCurrentUser(userEmail);
        boolean admin = isAdmin(current);

        String normType = (typeFilter != null && !typeFilter.isBlank() && !"ALL".equalsIgnoreCase(typeFilter))
                ? typeFilter.trim().toUpperCase(Locale.ROOT) : null;
        String normScope = (scopeFilter != null && !scopeFilter.isBlank() && !"ALL".equalsIgnoreCase(scopeFilter))
                ? scopeFilter.trim().toUpperCase(Locale.ROOT) : null;
        String normCat = (categoryFilter != null && !categoryFilter.isBlank() && !"ALL".equalsIgnoreCase(categoryFilter))
                ? categoryFilter.trim().toLowerCase(Locale.ROOT) : null;
        String normQ = (query != null && !query.isBlank())
                ? query.trim().toLowerCase(Locale.ROOT) : null;

        return presetRepository.findVisibleForDoctor(tenantId, current.getId())
                .stream()
                .filter(p -> {
                    String pType = (p.getItemType() != null && !p.getItemType().isBlank())
                            ? p.getItemType().toUpperCase(Locale.ROOT) : "MEDICINE";
                    String pVis = (p.getVisibility() != null && !p.getVisibility().isBlank())
                            ? p.getVisibility().toUpperCase(Locale.ROOT) : "PRIVATE";
                    if (normType != null && !normType.equals(pType)) return false;
                    if ("PRIVATE".equals(normScope) && !p.getDoctorId().equals(current.getId())) return false;
                    if ("HOSPITAL".equals(normScope) && !"HOSPITAL".equals(pVis)) return false;
                    if (normCat != null && !normCat.equals((p.getCategory() != null ? p.getCategory() : "").toLowerCase(Locale.ROOT))) return false;
                    if (pinnedOnly && !Boolean.TRUE.equals(p.getPinned())) return false;
                    if (normQ != null) {
                        String haystack = String.join(" ",
                                safe(p.getMedicineName()),
                                safe(p.getMedicineStrength()),
                                safe(p.getMedicineForm()),
                                safe(p.getRoute()),
                                safe(p.getCategory()),
                                safe(p.getDescription()),
                                safe(p.getInstructions()),
                                safe(p.getDetailsJson()),
                                pType
                        ).toLowerCase(Locale.ROOT);
                        if (!haystack.contains(normQ)) return false;
                    }
                    return true;
                })
                .map(p -> toResponse(p, current.getId(), admin))
                .toList();
    }

    /**
     * Creates a new Quick Pick or upserts a matching doctor-owned item (preserving backward compat
     * for Medicine auto-memory and bookmarking).
     */
    @Transactional
    public DoctorMedicinePresetResponse upsertForDoctor(String userEmail, DoctorMedicinePresetRequest req) {
        Long tenantId = accessGuard.requireTenantId();
        User current = requireCurrentUser(userEmail);
        boolean admin = isAdmin(current);

        String itemType = normalizeItemType(req.getItemType());
        String visibility = normalizeVisibility(req.getVisibility());
        String cleanName = req.getMedicineName().trim();
        String cleanStrength = "MEDICINE".equals(itemType) && req.getMedicineStrength() != null
                ? req.getMedicineStrength().trim() : "";
        String cleanForm = "MEDICINE".equals(itemType)
                ? ((req.getMedicineForm() != null && !req.getMedicineForm().isBlank())
                        ? req.getMedicineForm().trim().toUpperCase(Locale.ROOT) : "")
                : "";
        String validatedDetails = normalizeAndValidateDetailsJson(req.getDetailsJson(), itemType);

        Long validatedMedId = null;
        if ("MEDICINE".equals(itemType) && req.getMedicineId() != null) {
            Medicine med = medicineRepository.findActiveByIdForTenant(req.getMedicineId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", req.getMedicineId()));
            validatedMedId = med.getId();
            if (cleanStrength.isEmpty() && med.getStrength() != null) {
                cleanStrength = med.getStrength().trim();
            }
            if (cleanForm.isEmpty() && med.getForm() != null) {
                cleanForm = med.getForm().trim().toUpperCase(Locale.ROOT);
            }
        }

        Optional<DoctorMedicinePreset> existingOpt = Optional.empty();
        if ("MEDICINE".equals(itemType) && validatedMedId != null) {
            existingOpt = presetRepository.findFirstByTenantIdAndDoctorIdAndMedicineId(
                    tenantId, current.getId(), validatedMedId);
        }
        if (existingOpt.isEmpty() && "MEDICINE".equals(itemType)) {
            existingOpt = presetRepository.findFirstMatchingItem(
                    tenantId, current.getId(), itemType, cleanName, cleanStrength);
        }

        DoctorMedicinePreset preset = existingOpt.orElseGet(() -> {
            DoctorMedicinePreset created = DoctorMedicinePreset.builder()
                    .doctorId(current.getId())
                    .createdByName(current.getFullName())
                    .build();
            created.setTenantId(tenantId);
            return created;
        });

        applyFields(preset, itemType, visibility, validatedMedId, cleanName, cleanStrength, cleanForm, validatedDetails, req);
        DoctorMedicinePreset saved = presetRepository.save(preset);
        log.info("User {} saved quick pick '{}' (id={}, type={}, vis={}, tenant={})",
                current.getId(), saved.getMedicineName(), saved.getId(), saved.getItemType(), saved.getVisibility(), tenantId);
        return toResponse(saved, current.getId(), admin);
    }

    @Transactional
    public DoctorMedicinePresetResponse updateForDoctor(String userEmail, Long id, DoctorMedicinePresetRequest req) {
        Long tenantId = accessGuard.requireTenantId();
        User current = requireCurrentUser(userEmail);
        boolean admin = isAdmin(current);

        DoctorMedicinePreset preset = presetRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Quick pick item", "id", id));

        assertCanModify(preset, current.getId(), admin);

        String itemType = (req.getItemType() != null && !req.getItemType().isBlank())
                ? normalizeItemType(req.getItemType())
                : (preset.getItemType() != null ? preset.getItemType() : "MEDICINE");
        String visibility = (req.getVisibility() != null && !req.getVisibility().isBlank())
                ? normalizeVisibility(req.getVisibility())
                : (preset.getVisibility() != null ? preset.getVisibility() : "PRIVATE");
        String validatedDetails = req.getDetailsJson() != null
                ? normalizeAndValidateDetailsJson(req.getDetailsJson(), itemType)
                : preset.getDetailsJson();

        Long validatedMedId = "MEDICINE".equals(itemType) ? preset.getMedicineId() : null;
        if ("MEDICINE".equals(itemType) && req.getMedicineId() != null) {
            Medicine med = medicineRepository.findActiveByIdForTenant(req.getMedicineId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", req.getMedicineId()));
            validatedMedId = med.getId();
        }

        String cleanName = req.getMedicineName().trim();
        String cleanStrength = "MEDICINE".equals(itemType) && req.getMedicineStrength() != null
                ? req.getMedicineStrength().trim() : "";
        String cleanForm = "MEDICINE".equals(itemType)
                ? ((req.getMedicineForm() != null && !req.getMedicineForm().isBlank())
                        ? req.getMedicineForm().trim().toUpperCase(Locale.ROOT)
                        : (preset.getMedicineForm() != null ? preset.getMedicineForm() : ""))
                : "";

        applyFields(preset, itemType, visibility, validatedMedId, cleanName, cleanStrength, cleanForm, validatedDetails, req);
        return toResponse(presetRepository.save(preset), current.getId(), admin);
    }

    @Transactional
    public void deleteForDoctor(String userEmail, Long id) {
        Long tenantId = accessGuard.requireTenantId();
        User current = requireCurrentUser(userEmail);
        boolean admin = isAdmin(current);

        DoctorMedicinePreset preset = presetRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Quick pick item", "id", id));
        assertCanModify(preset, current.getId(), admin);
        presetRepository.delete(preset);
    }

    private void assertCanModify(DoctorMedicinePreset preset, Long currentUserId, boolean isAdmin) {
        boolean isOwner = preset.getDoctorId() != null && preset.getDoctorId().equals(currentUserId);
        boolean isHospitalShared = "HOSPITAL".equalsIgnoreCase(preset.getVisibility());
        if (isOwner) return;
        if (isHospitalShared && isAdmin) return;
        throw new SecurityException("You do not have permission to modify this Quick Pick item.");
    }

    private void applyFields(DoctorMedicinePreset preset,
                             String itemType,
                             String visibility,
                             Long medicineId,
                             String name,
                             String strength,
                             String form,
                             String detailsJson,
                             DoctorMedicinePresetRequest req) {
        preset.setItemType(itemType);
        preset.setVisibility(visibility);
        preset.setCategory(req.getCategory() != null ? req.getCategory().trim() : "");
        preset.setMedicineId(medicineId);
        preset.setMedicineName(name);
        preset.setMedicineStrength(strength);
        preset.setMedicineForm(form);
        preset.setDescription(req.getDescription() != null ? req.getDescription().trim() : "");
        preset.setInstructions(req.getInstructions() != null ? req.getInstructions().trim() : "");
        preset.setDetailsJson(detailsJson);

        if ("MEDICINE".equals(itemType)) {
            preset.setRoute(req.getRoute() != null ? req.getRoute().trim() : "");
            // Preserve nulls strictly — never coerce blank/irrelevant doses into meaningless 0s
            preset.setAm(req.getAm());
            preset.setNoon(req.getNoon());
            preset.setPm(req.getPm());
            preset.setTiming(req.getTiming() != null ? req.getTiming().trim() : "");
            preset.setDurationDays(req.getDurationDays());
            preset.setSos(Boolean.TRUE.equals(req.getSos()));
        } else {
            preset.setRoute(null);
            preset.setAm(null);
            preset.setNoon(null);
            preset.setPm(null);
            preset.setTiming(null);
            preset.setDurationDays(null);
            preset.setSos(false);
        }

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

    private DoctorMedicinePresetResponse toResponse(DoctorMedicinePreset p, Long currentUserId, boolean isAdmin) {
        String type = (p.getItemType() != null && !p.getItemType().isBlank()) ? p.getItemType() : "MEDICINE";
        String vis = (p.getVisibility() != null && !p.getVisibility().isBlank()) ? p.getVisibility() : "PRIVATE";
        boolean canEdit = (p.getDoctorId() != null && p.getDoctorId().equals(currentUserId))
                || ("HOSPITAL".equalsIgnoreCase(vis) && isAdmin);
        return DoctorMedicinePresetResponse.builder()
                .id(p.getId())
                .ownerDoctorId(p.getDoctorId())
                .createdByName(p.getCreatedByName())
                .canEdit(canEdit)
                .itemType(type)
                .category(p.getCategory())
                .visibility(vis)
                .medicineId(p.getMedicineId())
                .isCustom("MEDICINE".equals(type) && p.getMedicineId() == null)
                .medicineName(p.getMedicineName())
                .medicineStrength(p.getMedicineStrength())
                .medicineForm(p.getMedicineForm())
                .route(p.getRoute())
                .am(p.getAm())
                .noon(p.getNoon())
                .pm(p.getPm())
                .timing(p.getTiming())
                .durationDays(p.getDurationDays())
                .sos(Boolean.TRUE.equals(p.getSos()))
                .description(p.getDescription())
                .instructions(p.getInstructions())
                .detailsJson(p.getDetailsJson())
                .pinned(Boolean.TRUE.equals(p.getPinned()))
                .sortOrder(p.getSortOrder())
                .updatedAt(p.getUpdatedAt())
                .build();
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }
}
