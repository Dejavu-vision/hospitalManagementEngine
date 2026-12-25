package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.MedicineSearchDto;
import com.curamatrix.hsm.dto.request.MedicineRequest;
import com.curamatrix.hsm.dto.request.MedicineResolutionRequest.DictatedMedicineItem;
import com.curamatrix.hsm.dto.response.MedicineResolutionResponse;
import com.curamatrix.hsm.dto.response.MedicineResolutionResponse.MedicineResolutionResult;
import com.curamatrix.hsm.dto.response.MedicineResponse;
import com.curamatrix.hsm.entity.Medicine;
import com.curamatrix.hsm.entity.MedicineAuditLog;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.helper.MedicineMapper;
import com.curamatrix.hsm.repository.MedicineAuditLogRepository;
import com.curamatrix.hsm.repository.MedicineRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MedicineService {

    private final MedicineRepository medicineRepository;
    private final MedicineAuditLogRepository auditLogRepository;
    private final MedicineMapper medicineMapper;

    private static final int MAX_SEARCH_RESULTS = 50;
    private static final int MAX_BULK_IMPORT = 1000;
    private static final int MAX_RESOLUTION_CANDIDATES = 12;
    private static final Pattern CLEAN_MED_PATTERN = Pattern.compile("[*`.,()\\[\\]{}:;!?/\\\\_-]+");
    private static final Pattern FORM_WORD_PATTERN = Pattern.compile(
            "\\b(tab|tabs|tablet|tablets|cap|caps|capsule|capsules|syp|syrup|susp|suspension|inj|injection|injections|vial|amp|drops|drop|cream|oint|ointment|gel|inh|inhaler|rotacap|respule|spray|serum)\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern STRENGTH_NUM_PATTERN = Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final Pattern UNIT_ONLY_PATTERN = Pattern.compile("^(?:\\d+(?:\\.\\d+)?(?:mg|mcg|g|gm|ml|iu|%|l)?|mg|mcg|g|gm|ml|iu|l)$", Pattern.CASE_INSENSITIVE);

    private Long requireTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required.");
        }
        return tenantId;
    }

    private String currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "system";
    }

    private String clean(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private String normalizeForm(String form) {
        String c = clean(form);
        return c != null ? c.toUpperCase() : "TABLET";
    }

    private String cap(String v, int max) {
        if (v == null) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }

    private void writeAudit(Long tenantId, Long medicineId, String medicineName, String action, String details) {
        try {
            auditLogRepository.save(MedicineAuditLog.builder()
                    .tenantId(tenantId)
                    .medicineId(medicineId)
                    .medicineName(cap(medicineName, 250))
                    .action(action)
                    .actorEmail(cap(currentActor(), 150))
                    .details(details)
                    .build());
        } catch (Exception e) {
            log.warn("Failed to write medicine audit log ({}): {}", action, e.getMessage());
        }
    }

    // ─── Doctor / Consultation Search ────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MedicineSearchDto> searchMedicines(String query) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            return Collections.emptyList();
        }
        if (!StringUtils.hasText(query)) {
            return medicineRepository.findActiveForTenant(tenantId, PageRequest.of(0, 30))
                    .stream()
                    .map(medicineMapper::toDTO)
                    .collect(Collectors.toList());
        }
        String trimmedQuery = query.trim();
        return medicineRepository.searchActiveForTenant(
                        trimmedQuery,
                        tenantId,
                        PageRequest.of(0, MAX_SEARCH_RESULTS)
                )
                .stream()
                .map(medicineMapper::toDTO)
                .collect(Collectors.toList());
    }

    // ─── Admin / Catalogue Listing ───────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MedicineResponse> listMedicines(String search, String form, String category, Boolean active) {
        Long tenantId = requireTenantId();
        String s = clean(search);
        String f = clean(form);
        String c = clean(category);
        return medicineRepository.listForTenant(tenantId, s, f, c, active).stream()
                .map(medicineMapper::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MedicineAuditLog> getAuditLogs() {
        Long tenantId = requireTenantId();
        return auditLogRepository.findByTenantIdOrderByCreatedAtDesc(tenantId, PageRequest.of(0, 50));
    }

    // ─── Manual Create / Update / Toggle Status ──────────────────────────────

    @Transactional
    public MedicineResponse createMedicine(MedicineRequest request) {
        Long tenantId = requireTenantId();
        String name = request.getName().trim();
        String strength = clean(request.getStrength());
        String form = normalizeForm(request.getForm());

        if (medicineRepository.findDuplicate(tenantId, name, strength != null ? strength : "", form).isPresent()) {
            throw new DuplicateResourceException("Medicine", "name",
                    name + (strength != null ? " " + strength : "") + " (" + form + ")");
        }

        Medicine med = Medicine.builder()
                .name(cap(name, 200))
                .genericName(cap(clean(request.getGenericName()), 200))
                .brand(cap(clean(request.getBrand()), 200))
                .composition(cap(clean(request.getComposition()), 1000))
                .aliases(cap(clean(request.getAliases()), 1000))
                .strength(cap(strength, 100))
                .form(cap(form, 60))
                .category(cap(clean(request.getCategory()), 100))
                .manufacturer(cap(clean(request.getManufacturer()), 200))
                .tenantId(tenantId)
                .isActive(request.getIsActive() == null || Boolean.TRUE.equals(request.getIsActive()))
                .isInsurancePayable(request.getIsInsurancePayable() == null || Boolean.TRUE.equals(request.getIsInsurancePayable()))
                .createdBy(currentActor())
                .updatedBy(currentActor())
                .build();

        med = medicineRepository.save(med);
        writeAudit(tenantId, med.getId(), med.getName(), "CREATE",
                "Created medicine: " + med.getName() + " " + (med.getStrength() != null ? med.getStrength() : "") + " (" + med.getForm() + ")");
        return medicineMapper.toResponse(med);
    }

    @Transactional
    public MedicineResponse updateMedicine(Long id, MedicineRequest request) {
        Long tenantId = requireTenantId();
        Medicine med = medicineRepository.findByIdForTenant(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", id));

        // Legacy shared catalog rows (tenantId == null) cannot be overwritten cross-tenant by a hospital admin
        if (med.getTenantId() != null && !med.getTenantId().equals(tenantId)) {
            throw new AccessDeniedException("You cannot modify a medicine belonging to another hospital.");
        }

        String name = request.getName().trim();
        String strength = clean(request.getStrength());
        String form = normalizeForm(request.getForm());

        Optional<Medicine> dup = medicineRepository.findDuplicate(tenantId, name, strength != null ? strength : "", form);
        if (dup.isPresent() && !dup.get().getId().equals(id)) {
            throw new DuplicateResourceException("Medicine", "name",
                    name + (strength != null ? " " + strength : "") + " (" + form + ")");
        }

        med.setName(cap(name, 200));
        med.setGenericName(cap(clean(request.getGenericName()), 200));
        med.setBrand(cap(clean(request.getBrand()), 200));
        med.setComposition(cap(clean(request.getComposition()), 1000));
        med.setAliases(cap(clean(request.getAliases()), 1000));
        med.setStrength(cap(strength, 100));
        med.setForm(cap(form, 60));
        med.setCategory(cap(clean(request.getCategory()), 100));
        med.setManufacturer(cap(clean(request.getManufacturer()), 200));
        if (request.getIsActive() != null) med.setIsActive(request.getIsActive());
        if (request.getIsInsurancePayable() != null) med.setIsInsurancePayable(request.getIsInsurancePayable());
        if (med.getTenantId() == null) med.setTenantId(tenantId);
        med.setUpdatedBy(currentActor());

        med = medicineRepository.save(med);
        writeAudit(tenantId, med.getId(), med.getName(), "UPDATE",
                "Updated medicine details: " + med.getName() + " " + (med.getStrength() != null ? med.getStrength() : "") + " (" + med.getForm() + ")");
        return medicineMapper.toResponse(med);
    }

    @Transactional
    public MedicineResponse setMedicineActive(Long id, boolean active) {
        Long tenantId = requireTenantId();
        Medicine med = medicineRepository.findByIdForTenant(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Medicine", "id", id));

        if (med.getTenantId() != null && !med.getTenantId().equals(tenantId)) {
            throw new AccessDeniedException("You cannot modify a medicine belonging to another hospital.");
        }
        med.setIsActive(active);
        med.setUpdatedBy(currentActor());
        med = medicineRepository.save(med);

        writeAudit(tenantId, med.getId(), med.getName(), active ? "ACTIVATE" : "DEACTIVATE",
                (active ? "Activated" : "Deactivated") + " medicine: " + med.getName());
        return medicineMapper.toResponse(med);
    }

    // ─── Bulk Excel / CSV Import ─────────────────────────────────────────────

    @Transactional
    public Map<String, Object> bulkImportMedicines(List<MedicineRequest> requests) {
        Long tenantId = requireTenantId();
        if (requests == null || requests.isEmpty()) {
            throw new IllegalArgumentException("No medicines provided to import.");
        }
        if (requests.size() > MAX_BULK_IMPORT) {
            throw new IllegalArgumentException("Maximum " + MAX_BULK_IMPORT + " medicines can be imported at once.");
        }

        // Preload existing keys for fast O(1) duplicate detection
        List<Medicine> existingAll = medicineRepository.listForTenant(tenantId, null, null, null, null);
        Set<String> existingKeys = new HashSet<>();
        for (Medicine m : existingAll) {
            existingKeys.add(dedupKey(m.getName(), m.getStrength(), m.getForm()));
        }

        Set<String> seenInFile = new HashSet<>();
        List<Medicine> toSave = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int skipped = 0;
        String actor = currentActor();

        for (int i = 0; i < requests.size(); i++) {
            MedicineRequest req = requests.get(i);
            int rowNum = i + 1;
            if (req == null || !StringUtils.hasText(req.getName())) {
                errors.add("Row " + rowNum + ": Medicine name is required.");
                skipped++;
                continue;
            }
            String name = req.getName().trim();
            if (name.length() < 2 || name.length() > 200) {
                errors.add("Row " + rowNum + " (\"" + name + "\"): Name must be between 2 and 200 characters.");
                skipped++;
                continue;
            }
            String strength = clean(req.getStrength());
            String form = normalizeForm(req.getForm());
            String key = dedupKey(name, strength, form);

            if (!seenInFile.add(key)) {
                errors.add("Row " + rowNum + " (\"" + name + "\"): Duplicate row in file.");
                skipped++;
                continue;
            }
            if (existingKeys.contains(key)) {
                skipped++;
                continue;
            }

            Medicine med = Medicine.builder()
                    .name(cap(name, 200))
                    .genericName(cap(clean(req.getGenericName()), 200))
                    .brand(cap(clean(req.getBrand()), 200))
                    .composition(cap(clean(req.getComposition()), 1000))
                    .aliases(cap(clean(req.getAliases()), 1000))
                    .strength(cap(strength, 100))
                    .form(cap(form, 60))
                    .category(cap(clean(req.getCategory()), 100))
                    .manufacturer(cap(clean(req.getManufacturer()), 200))
                    .tenantId(tenantId)
                    .isActive(req.getIsActive() == null || Boolean.TRUE.equals(req.getIsActive()))
                    .isInsurancePayable(req.getIsInsurancePayable() == null || Boolean.TRUE.equals(req.getIsInsurancePayable()))
                    .createdBy(actor)
                    .updatedBy(actor)
                    .build();
            toSave.add(med);
            existingKeys.add(key);
        }

        if (!toSave.isEmpty()) {
            medicineRepository.saveAll(toSave);
        }

        writeAudit(tenantId, null, "Bulk Import", "IMPORT",
                "Imported " + toSave.size() + " medicine(s), skipped " + skipped + ", errors " + errors.size());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("created", toSave.size());
        summary.put("skipped", skipped);
        summary.put("errors", errors);
        return summary;
    }

    // ─── AI Scribe / Voice Rx Authoritative Catalogue Resolution ─────────────

    /**
     * Resolves dictated medicine names strictly against the authenticated hospital's
     * ACTIVE medicine catalogue using name, brand, generic name, composition,
     * strength, dosage form, and approved aliases.
     *
     * Rules:
     *  - Never guesses or substitutes an unmatched drug.
     *  - If multiple active brands/strengths/forms match, returns AMBIGUOUS with candidates so the doctor selects.
     *  - If zero records match, returns NOT_FOUND for clarification.
     *  - Preserves spokenName verbatim for audit.
     */
    @Transactional(readOnly = true)
    public MedicineResolutionResponse resolveDictatedMedicines(List<DictatedMedicineItem> items) {
        Long tenantId = requireTenantId();
        if (items == null || items.isEmpty()) {
            return MedicineResolutionResponse.builder()
                    .tenantId(tenantId)
                    .results(Collections.emptyList())
                    .build();
        }
        List<MedicineResolutionResult> results = items.stream()
                .map(item -> resolveSingleForTenant(
                        item != null ? item.getSpokenName() : null,
                        item != null ? item.getStrength() : null,
                        item != null ? item.getForm() : null,
                        tenantId))
                .toList();
        return MedicineResolutionResponse.builder()
                .tenantId(tenantId)
                .results(results)
                .build();
    }

    @Transactional(readOnly = true)
    public MedicineResolutionResult resolveSingleForTenant(String rawSpokenName, String rawStrength, String rawForm, Long tenantId) {
        String spokenName = rawSpokenName != null ? rawSpokenName.trim() : "";
        String spokenStrength = rawStrength != null ? rawStrength.trim() : "";
        String spokenForm = rawForm != null ? rawForm.trim() : "";

        if (spokenName.length() < 2) {
            return MedicineResolutionResult.builder()
                    .spokenName(spokenName)
                    .spokenStrength(spokenStrength)
                    .spokenForm(spokenForm)
                    .status("NOT_FOUND")
                    .candidates(Collections.emptyList())
                    .reason("Unclear or empty dictated medicine name; clarification required.")
                    .build();
        }

        String coreName = normalizeMedText(spokenName);
        List<String> alphaTokens = extractAlphaTokens(spokenName);
        if (alphaTokens.isEmpty()) {
            return MedicineResolutionResult.builder()
                    .spokenName(spokenName)
                    .spokenStrength(spokenStrength)
                    .spokenForm(spokenForm)
                    .status("NOT_FOUND")
                    .candidates(Collections.emptyList())
                    .reason("No identifiable medicine name found in dictation; clarification required.")
                    .build();
        }

        LinkedHashSet<String> queries = new LinkedHashSet<>();
        queries.add(spokenName);
        if (!coreName.isEmpty()) queries.add(coreName);
        String alphaJoined = String.join(" ", alphaTokens);
        if (!alphaJoined.isEmpty()) queries.add(alphaJoined);
        if (alphaTokens.get(0).length() >= 3) queries.add(alphaTokens.get(0));

        // Gather unique active hospital candidates across all search terms
        LinkedHashMap<Long, Medicine> pool = new LinkedHashMap<>();
        for (String q : queries) {
            List<Medicine> found = medicineRepository.searchActiveForTenant(q, tenantId, PageRequest.of(0, MAX_SEARCH_RESULTS));
            for (Medicine m : found) {
                pool.putIfAbsent(m.getId(), m);
            }
        }

        // Evaluate every candidate with strict safety rules
        List<ScoredMedicine> scored = new ArrayList<>();
        for (Medicine cand : pool.values()) {
            int score = scoreExactCatalogMatch(spokenName, spokenStrength, spokenForm, alphaTokens, cand);
            if (score > 0) {
                scored.add(new ScoredMedicine(cand, score));
            }
        }

        if (scored.isEmpty()) {
            return MedicineResolutionResult.builder()
                    .spokenName(spokenName)
                    .spokenStrength(spokenStrength)
                    .spokenForm(spokenForm)
                    .status("NOT_FOUND")
                    .candidates(Collections.emptyList())
                    .reason("No active match found in this hospital's medicine catalogue. Verify spelling or clarify before prescribing.")
                    .build();
        }

        scored.sort(Comparator.comparingInt(ScoredMedicine::score).reversed()
                .thenComparing(s -> safeLower(s.medicine().getName()))
                .thenComparing(s -> safeLower(s.medicine().getStrength())));

        int topScore = scored.get(0).score();

        // Only treat as exact-tier if score >= 95; otherwise keep all matched candidates for doctor selection
        List<ScoredMedicine> topTier;
        if (topScore >= 98) {
            topTier = scored.stream().filter(s -> s.score() == topScore).toList();
        } else {
            topTier = scored.stream().filter(s -> s.score() >= topScore - 2).toList();
        }

        // If the doctor did NOT specify strength/form and multiple active strengths/forms exist for the same drug,
        // ALWAYS return AMBIGUOUS so the doctor explicitly selects the strength/brand/form.
        if (scored.size() == 1 && topScore >= 90) {
            Medicine only = scored.get(0).medicine();
            return MedicineResolutionResult.builder()
                    .spokenName(spokenName)
                    .spokenStrength(spokenStrength)
                    .spokenForm(spokenForm)
                    .status("MATCHED")
                    .matchedMedicine(medicineMapper.toDTO(only))
                    .candidates(List.of(medicineMapper.toDTO(only)))
                    .reason("Unambiguous match in this hospital's active medicine catalogue.")
                    .build();
        }

        if (topTier.size() == 1 && topScore >= 98) {
            Medicine exact = topTier.get(0).medicine();
            return MedicineResolutionResult.builder()
                    .spokenName(spokenName)
                    .spokenStrength(spokenStrength)
                    .spokenForm(spokenForm)
                    .status("MATCHED")
                    .matchedMedicine(medicineMapper.toDTO(exact))
                    .candidates(List.of(medicineMapper.toDTO(exact)))
                    .reason("Exact match on medicine name, strength, and form in this hospital's catalogue.")
                    .build();
        }

        List<MedicineSearchDto> candidateDtos = scored.stream()
                .limit(MAX_RESOLUTION_CANDIDATES)
                .map(s -> medicineMapper.toDTO(s.medicine()))
                .toList();

        return MedicineResolutionResult.builder()
                .spokenName(spokenName)
                .spokenStrength(spokenStrength)
                .spokenForm(spokenForm)
                .status("AMBIGUOUS")
                .matchedMedicine(null)
                .candidates(candidateDtos)
                .reason("Multiple active hospital catalogue entries (" + scored.size() + ") matched \"" + spokenName
                        + "\". Please select the exact brand, strength, and dosage form.")
                .build();
    }

    private int scoreExactCatalogMatch(String spokenName, String spokenStrength, String spokenForm,
                                       List<String> qTokens, Medicine candidate) {
        List<String> sStrNums = extractStrengthNums(spokenName + " " + spokenStrength);
        List<String> cStrNums = extractStrengthNums(safeStr(candidate.getName()) + " " + safeStr(candidate.getStrength()));

        // Strict strength safety: if doctor stated strength number(s) and candidate states non-matching number(s), reject
        if (!sStrNums.isEmpty() && !cStrNums.isEmpty()) {
            boolean allMatch = sStrNums.stream().allMatch(cStrNums::contains);
            if (!allMatch) return 0;
        }

        // Strict form safety: reject if both specify conflicting dosage forms
        String sForm = normalizeDosageForm(spokenForm);
        if (sForm.isEmpty()) sForm = detectExplicitForm(spokenName);
        String cForm = normalizeDosageForm(candidate.getForm());
        if (cForm.isEmpty()) cForm = detectExplicitForm(candidate.getName());
        if (!sForm.isEmpty() && !cForm.isEmpty() && !sForm.equals(cForm)) {
            return 0;
        }

        String qKey = qTokens.stream().sorted().collect(Collectors.joining(" "));

        int nameBonus = matchFieldScore(qKey, qTokens, candidate.getName(), 0, sStrNums, cStrNums, sForm, cForm);
        int aliasBonus = matchAliasesScore(qKey, qTokens, candidate.getAliases(), -1, sStrNums, cStrNums, sForm, cForm);
        int brandBonus = matchFieldScore(qKey, qTokens, candidate.getBrand(), -2, sStrNums, cStrNums, sForm, cForm);
        int genericBonus = matchFieldScore(qKey, qTokens, candidate.getGenericName(), -3, sStrNums, cStrNums, sForm, cForm);
        int compBonus = matchCompositionScore(qTokens, candidate.getComposition(), sStrNums, cStrNums, sForm, cForm);

        return Math.max(nameBonus, Math.max(aliasBonus, Math.max(brandBonus, Math.max(genericBonus, compBonus))));
    }

    private int matchFieldScore(String qKey, List<String> qTokens, String fieldValue, int bonus,
                                List<String> sStrNums, List<String> cStrNums, String sForm, String cForm) {
        if (fieldValue == null || fieldValue.isBlank()) return 0;
        List<String> cTokens = extractAlphaTokens(fieldValue);
        if (cTokens.isEmpty()) return 0;
        String cKey = cTokens.stream().sorted().collect(Collectors.joining(" "));

        if (!qKey.equals(cKey)) return 0;

        int base;
        if (!sStrNums.isEmpty() && !cStrNums.isEmpty()) {
            base = (sStrNums.size() == cStrNums.size()) ? 100 : 94;
        } else if (sStrNums.isEmpty() && cStrNums.isEmpty()) {
            base = 98;
        } else {
            // One side omitted strength — still a valid candidate, must be disambiguated if multiple strengths exist
            base = 90;
        }
        if (!sForm.isEmpty() && sForm.equals(cForm)) {
            base += 1;
        }
        return Math.min(100, base + bonus);
    }

    private int matchAliasesScore(String qKey, List<String> qTokens, String aliasesCsv, int bonus,
                                  List<String> sStrNums, List<String> cStrNums, String sForm, String cForm) {
        if (aliasesCsv == null || aliasesCsv.isBlank()) return 0;
        int best = 0;
        for (String alias : aliasesCsv.split("[,;\\n]+")) {
            String trimmed = alias.trim();
            if (trimmed.length() < 2) continue;
            best = Math.max(best, matchFieldScore(qKey, qTokens, trimmed, bonus, sStrNums, cStrNums, sForm, cForm));
        }
        return best;
    }

    private int matchCompositionScore(List<String> qTokens, String composition,
                                      List<String> sStrNums, List<String> cStrNums, String sForm, String cForm) {
        if (composition == null || composition.isBlank() || qTokens.isEmpty()) return 0;
        Set<String> compTokens = new HashSet<>(extractAlphaTokens(composition));
        if (compTokens.isEmpty()) return 0;
        boolean allPresent = qTokens.stream().allMatch(compTokens::contains);
        if (!allPresent) return 0;
        // Composition match always stays below exact brand/name match so doctor selects when multiple brands share a salt
        int base = (!sStrNums.isEmpty() && !cStrNums.isEmpty() && sStrNums.size() == cStrNums.size()) ? 88 : 84;
        if (!sForm.isEmpty() && sForm.equals(cForm)) base += 1;
        return base;
    }

    private String normalizeMedText(String s) {
        if (s == null) return "";
        String t = CLEAN_MED_PATTERN.matcher(s.toLowerCase(Locale.ROOT)).replaceAll(" ");
        t = FORM_WORD_PATTERN.matcher(t).replaceAll(" ");
        return t.replaceAll("\\s+", " ").trim();
    }

    private List<String> extractAlphaTokens(String s) {
        String norm = normalizeMedText(s);
        if (norm.isEmpty()) return Collections.emptyList();
        return Arrays.stream(norm.split(" "))
                .filter(t -> !t.isEmpty() && !UNIT_ONLY_PATTERN.matcher(t).matches())
                .toList();
    }

    private List<String> extractStrengthNums(String s) {
        if (s == null || s.isBlank()) return Collections.emptyList();
        String cleaned = s.toLowerCase(Locale.ROOT).replaceAll("[,]", "");
        Matcher m = STRENGTH_NUM_PATTERN.matcher(cleaned);
        TreeSet<String> nums = new TreeSet<>();
        while (m.find()) {
            try {
                double d = Double.parseDouble(m.group());
                nums.add(d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d));
            } catch (NumberFormatException ignored) {
                nums.add(m.group());
            }
        }
        return new ArrayList<>(nums);
    }

    private String normalizeDosageForm(String form) {
        String u = safeStr(form).toUpperCase(Locale.ROOT).trim();
        if (u.isEmpty()) return "";
        if (u.startsWith("TAB")) return "TABLET";
        if (u.startsWith("CAP")) return "CAPSULE";
        if (u.startsWith("SYR") || u.startsWith("SUSP")) return "SYRUP";
        if (u.startsWith("INJ")) return "INJECTION";
        if (u.startsWith("DROP")) return "DROPS";
        if (u.startsWith("CREAM")) return "CREAM";
        if (u.startsWith("OINT")) return "OINTMENT";
        if (u.startsWith("GEL")) return "GEL";
        if (u.startsWith("INH") || u.startsWith("RESP")) return "INHALER";
        return u;
    }

    private String detectExplicitForm(String text) {
        String t = safeLower(text);
        if (t.matches(".*\\b(inj|injection|injections|vial|amp)\\b.*")) return "INJECTION";
        if (t.matches(".*\\b(syp|syrup|susp|suspension)\\b.*")) return "SYRUP";
        if (t.matches(".*\\b(drops|drop)\\b.*")) return "DROPS";
        if (t.matches(".*\\bcream\\b.*")) return "CREAM";
        if (t.matches(".*\\b(oint|ointment)\\b.*")) return "OINTMENT";
        if (t.matches(".*\\bgel\\b.*")) return "GEL";
        if (t.matches(".*\\b(inh|inhaler|rotacap|respule)\\b.*")) return "INHALER";
        if (t.matches(".*\\b(cap|caps|capsule|capsules)\\b.*")) return "CAPSULE";
        if (t.matches(".*\\b(tab|tabs|tablet|tablets)\\b.*")) return "TABLET";
        return "";
    }

    private String safeStr(String s) { return s == null ? "" : s; }
    private String safeLower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }

    private record ScoredMedicine(Medicine medicine, int score) {}

    private String dedupKey(String name, String strength, String form) {
        String n = name != null ? name.trim().toLowerCase() : "";
        String s = strength != null ? strength.trim().toLowerCase() : "";
        String f = form != null ? form.trim().toLowerCase() : "tablet";
        return n + "|" + s + "|" + f;
    }
}
