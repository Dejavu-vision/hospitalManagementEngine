package com.curamatrix.hsm.config;

import com.curamatrix.hsm.dto.lab.*;
import com.curamatrix.hsm.entity.InvestigationMaster;
import com.curamatrix.hsm.entity.LabCategory;
import com.curamatrix.hsm.enums.*;
import com.curamatrix.hsm.repository.InvestigationMasterRepository;
import com.curamatrix.hsm.repository.InvestigationTemplateRepository;
import com.curamatrix.hsm.repository.LabCategoryRepository;
import com.curamatrix.hsm.service.InvestigationPanelService;
import com.curamatrix.hsm.service.InvestigationTemplateService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Idempotent demonstration seed catalogue for the Central Investigation Master.
 * Reference ranges seeded here are clearly marked demoDefault=true and must be
 * reviewed and approved by qualified laboratory professionals before production use.
 */
@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class LabMasterSeeder {

    private final LabCategoryRepository categoryRepository;
    private final InvestigationMasterRepository masterRepository;
    private final InvestigationTemplateRepository templateRepository;
    private final InvestigationTemplateService templateService;
    private final InvestigationPanelService panelService;
    private final ObjectMapper objectMapper;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void seedCentralCatalogue() {
        Map<String, LabCategory> cats = seedCategories();
        seedAllInvestigations(cats);
        log.info("Central Lab Investigation Master demonstration seed check completed.");
    }

    private Map<String, LabCategory> seedCategories() {
        List<String[]> defs = List.of(
                new String[]{"HEMATOLOGY", "Hematology", "Blood cells, hemoglobin, coagulation and ESR studies", "1"},
                new String[]{"BIOCHEMISTRY", "Biochemistry", "Metabolic, hepatic, renal, lipid, glucose and enzyme assays", "2"},
                new String[]{"CLINICAL_PATHOLOGY", "Clinical Pathology", "Urine, stool, body fluid and semen routine examinations", "3"},
                new String[]{"MICROBIOLOGY", "Microbiology", "Culture, Gram stain, AFB and antimicrobial susceptibility testing", "4"},
                new String[]{"IMMUNOLOGY", "Immunology", "Hormones, thyroid, vitamins, autoantibodies and immune markers", "5"},
                new String[]{"SEROLOGY", "Serology", "Infectious serology, viral markers and agglutination tests", "6"},
                new String[]{"HISTOPATHOLOGY", "Histopathology", "Tissue biopsy processing and histopathological reporting", "7"},
                new String[]{"CYTOLOGY", "Cytology", "FNAC, Pap smear and exfoliative fluid cytology", "8"},
                new String[]{"MOLECULAR_DIAGNOSTICS", "Molecular Diagnostics", "PCR, RT-PCR and nucleic acid amplification assays", "9"}
        );
        Map<String, LabCategory> map = new LinkedHashMap<>();
        for (String[] def : defs) {
            LabCategory cat = categoryRepository.findByCodeAndTenantIdIsNull(def[0])
                    .orElseGet(() -> categoryRepository.save(LabCategory.builder()
                            .tenantId(null)
                            .code(def[0])
                            .name(def[1])
                            .description(def[2])
                            .displayOrder(Integer.parseInt(def[3]))
                            .active(true)
                            .build()));
            map.put(def[0], cat);
        }
        return map;
    }

    private void seedAllInvestigations(Map<String, LabCategory> cats) {
        LabCategory hem = cats.get("HEMATOLOGY");
        LabCategory bio = cats.get("BIOCHEMISTRY");
        LabCategory clin = cats.get("CLINICAL_PATHOLOGY");
        LabCategory micro = cats.get("MICROBIOLOGY");
        LabCategory immuno = cats.get("IMMUNOLOGY");

        // 1. Complete Blood Count (CBC)
        seedInvestigation("CBC", "Complete Blood Count (CBC)", hem, "Routine Hematology",
                InvestigationType.PANEL, "Whole Blood (EDTA)", "Lavender Top EDTA (2 mL)", "#8b5cf6",
                "Invert gently 8-10 times immediately after collection. Avoid clotting.",
                "5-Part Automated Hematology Analyzer + Microscopy", "4 Hours", false,
                TemplateType.MULTI_PARAMETER,
                List.of(
                        num("HB", "Hemoglobin", "g/dL", 1, "13.0", "17.0", "7.0", "20.0", 1,
                                List.of(
                                        range(Gender.MALE, RangeAgeGroup.ADULT, "g/dL", "13.0", "17.0", "7.0", "20.0"),
                                        range(Gender.FEMALE, RangeAgeGroup.ADULT, "g/dL", "12.0", "15.5", "7.0", "20.0"),
                                        range(null, RangeAgeGroup.PEDIATRIC, "g/dL", "11.0", "14.5", "7.0", "19.0")
                                )),
                        num("RBC", "RBC Count", "10^6/uL", 2, "4.5", "5.9", "2.5", "7.5", 2,
                                List.of(
                                        range(Gender.MALE, RangeAgeGroup.ADULT, "10^6/uL", "4.5", "5.9", "2.5", "7.5"),
                                        range(Gender.FEMALE, RangeAgeGroup.ADULT, "10^6/uL", "4.0", "5.2", "2.5", "7.0")
                                )),
                        num("WBC", "Total WBC Count", "cells/uL", 0, "4000", "11000", "2000", "30000", 3,
                                List.of(range(null, RangeAgeGroup.ALL, "cells/uL", "4000", "11000", "2000", "30000"))),
                        num("PLT", "Platelet Count", "10^3/uL", 0, "150", "450", "50", "1000", 4,
                                List.of(range(null, RangeAgeGroup.ALL, "10^3/uL", "150", "450", "50", "1000"))),
                        num("HCT", "Hematocrit (PCV)", "%", 1, "36", "50", "20", "60", 5,
                                List.of(range(null, RangeAgeGroup.ALL, "%", "36", "50", "20", "60"))),
                        num("MCV", "MCV", "fL", 1, "80", "100", null, null, 6,
                                List.of(range(null, RangeAgeGroup.ALL, "fL", "80", "100", null, null))),
                        num("MCH", "MCH", "pg", 1, "27", "32", null, null, 7,
                                List.of(range(null, RangeAgeGroup.ALL, "pg", "27", "32", null, null))),
                        num("MCHC", "MCHC", "g/dL", 1, "32", "36", null, null, 8,
                                List.of(range(null, RangeAgeGroup.ALL, "g/dL", "32", "36", null, null))),
                        num("NEUT", "Neutrophils", "%", 1, "40", "75", null, null, 9,
                                List.of(range(null, RangeAgeGroup.ALL, "%", "40", "75", null, null))),
                        num("LYMPH", "Lymphocytes", "%", 1, "20", "45", null, null, 10,
                                List.of(range(null, RangeAgeGroup.ALL, "%", "20", "45", null, null)))
                ),
                "Demo hematology template. Correlate with peripheral smear if flagged."
        );

        // 2. ESR
        seedInvestigation("ESR", "Erythrocyte Sedimentation Rate (ESR)", hem, "Routine Hematology",
                InvestigationType.SINGLE, "Whole Blood (EDTA/Citrate)", "Black / Lavender Top", "#1f2937",
                "Process within 2 hours of collection at room temperature.",
                "Westergren Automated / Modified Method", "2 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("ESR_VAL", "ESR (1st Hour)", "mm/hr", 0, "0", "20", null, "100", 1,
                        List.of(
                                range(Gender.MALE, RangeAgeGroup.ADULT, "mm/hr", "0", "15", null, "100"),
                                range(Gender.FEMALE, RangeAgeGroup.ADULT, "mm/hr", "0", "20", null, "100")
                        ))),
                "Non-specific inflammatory marker."
        );

        // 3. Hemoglobin
        seedInvestigation("HB_SINGLE", "Hemoglobin", hem, "Routine Hematology",
                InvestigationType.SINGLE, "Whole Blood (EDTA)", "Lavender Top EDTA (2 mL)", "#8b5cf6",
                "Mix gently by inversion.",
                "Cyanmethemoglobin / SLS Photometry", "2 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("HB_CONC", "Hemoglobin", "g/dL", 1, "12.0", "17.0", "7.0", "20.0", 1,
                        List.of(
                                range(Gender.MALE, RangeAgeGroup.ADULT, "g/dL", "13.0", "17.0", "7.0", "20.0"),
                                range(Gender.FEMALE, RangeAgeGroup.ADULT, "g/dL", "12.0", "15.5", "7.0", "20.0")
                        ))),
                "Stand-alone hemoglobin estimation."
        );

        // 4. Blood Glucose
        seedInvestigation("GLUCOSE_FBSPP", "Blood Glucose (Fasting & PP)", bio, "Diabetes & Metabolism",
                InvestigationType.PANEL, "Fluoride Plasma", "Grey Top Sodium Fluoride (2 mL)", "#94a3b8",
                "Minimum 8-10 hours overnight fasting required for Fasting sample; 2 hrs post-meal for PP.",
                "Hexokinase / GOD-POD Enzymatic", "2 Hours", true,
                TemplateType.MULTI_PARAMETER,
                List.of(
                        num("FBS", "Fasting Blood Glucose", "mg/dL", 1, "70", "99", "45", "400", 1,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "70", "99", "45", "400"))),
                        num("PPBS", "Postprandial Blood Glucose (2 Hr)", "mg/dL", 1, "70", "139", "45", "450", 2,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "70", "139", "45", "450")))
                ),
                "Demo ADA-aligned screening cutoffs. Verify per clinical laboratory policy."
        );

        // 5. HbA1c
        seedInvestigation("HBA1C", "HbA1c (Glycated Hemoglobin)", bio, "Diabetes & Metabolism",
                InvestigationType.SINGLE, "Whole Blood (EDTA)", "Lavender Top EDTA (2 mL)", "#8b5cf6",
                "Fasting not required.",
                "HPLC (NGSP Certified)", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("HBA1C_PCT", "HbA1c", "%", 1, "4.0", "5.6", null, "15.0", 1,
                        List.of(range(null, RangeAgeGroup.ALL, "%", "4.0", "5.6", null, "15.0")))),
                "Non-diabetic: <5.7% | Prediabetes: 5.7-6.4% | Diabetes: >=6.5% (demo guidance)."
        );

        // 6. Lipid Profile
        seedInvestigation("LIPID_PROFILE", "Lipid Profile", bio, "Cardiovascular Risk",
                InvestigationType.PANEL, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "10-12 hours overnight fasting preferred. Water permitted.",
                "Enzymatic Colorimetric Photometry", "4 Hours", true,
                TemplateType.MULTI_PARAMETER,
                List.of(
                        num("TC", "Total Cholesterol", "mg/dL", 1, "0", "199", null, "400", 1,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "0", "199", null, "400"))),
                        num("TG", "Triglycerides", "mg/dL", 1, "0", "149", null, "800", 2,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "0", "149", null, "800"))),
                        num("HDL", "HDL Cholesterol", "mg/dL", 1, "40", "80", null, null, 3,
                                List.of(
                                        range(Gender.MALE, RangeAgeGroup.ADULT, "mg/dL", "40", "70", null, null),
                                        range(Gender.FEMALE, RangeAgeGroup.ADULT, "mg/dL", "50", "80", null, null)
                                )),
                        num("LDL", "LDL Cholesterol", "mg/dL", 1, "0", "129", null, null, 4,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "0", "129", null, null))),
                        num("VLDL", "VLDL Cholesterol", "mg/dL", 1, "5", "30", null, null, 5,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "5", "30", null, null)))
                ),
                "Fasting lipid panel."
        );

        // 7. Liver Function Test (Panel + Independently Orderable Child Tests)
        InvestigationMaster alt = seedInvestigation("LFT_ALT", "ALT (SGPT)", bio, "Hepatic Enzymes",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Avoid hemolysis.", "IFCC UV Kinetic", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("ALT", "ALT (SGPT)", "U/L", 1, "0", "45", null, "1000", 1,
                        List.of(range(Gender.MALE, RangeAgeGroup.ADULT, "U/L", "0", "45", null, "1000"),
                                range(Gender.FEMALE, RangeAgeGroup.ADULT, "U/L", "0", "35", null, "1000")))),
                null);
        InvestigationMaster ast = seedInvestigation("LFT_AST", "AST (SGOT)", bio, "Hepatic Enzymes",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Avoid hemolysis.", "IFCC UV Kinetic", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("AST", "AST (SGOT)", "U/L", 1, "0", "40", null, "1000", 1,
                        List.of(range(null, RangeAgeGroup.ALL, "U/L", "0", "40", null, "1000")))),
                null);
        InvestigationMaster alp = seedInvestigation("LFT_ALP", "Alkaline Phosphatase (ALP)", bio, "Hepatic Enzymes",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Serum preferred.", "PNPP Kinetic", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("ALP", "Alkaline Phosphatase", "U/L", 0, "40", "130", null, null, 1,
                        List.of(range(null, RangeAgeGroup.ADULT, "U/L", "40", "130", null, null)))),
                null);
        InvestigationMaster tbil = seedInvestigation("LFT_TBIL", "Total Bilirubin", bio, "Hepatic Panel",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Protect sample from bright light.", "Diazo Photometry", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("TBIL", "Total Bilirubin", "mg/dL", 2, "0.2", "1.2", null, "15.0", 1,
                        List.of(range(null, RangeAgeGroup.ADULT, "mg/dL", "0.2", "1.2", null, "15.0")))),
                null);
        InvestigationMaster dbil = seedInvestigation("LFT_DBIL", "Direct Bilirubin", bio, "Hepatic Panel",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Protect sample from bright light.", "Diazo Photometry", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("DBIL", "Direct Bilirubin", "mg/dL", 2, "0.0", "0.3", null, null, 1,
                        List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "0.0", "0.3", null, null)))),
                null);
        InvestigationMaster alb = seedInvestigation("LFT_ALB", "Serum Albumin", bio, "Hepatic Proteins",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Standard venous collection.", "Bromocresol Green (BCG)", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("ALB", "Albumin", "g/dL", 1, "3.5", "5.2", "1.5", null, 1,
                        List.of(range(null, RangeAgeGroup.ALL, "g/dL", "3.5", "5.2", "1.5", null)))),
                null);
        InvestigationMaster tprot = seedInvestigation("LFT_TPROT", "Total Protein", bio, "Hepatic Proteins",
                InvestigationType.SINGLE, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Standard venous collection.", "Biuret Colorimetric", "4 Hours", false,
                TemplateType.SINGLE_VALUE,
                List.of(num("TPROT", "Total Protein", "g/dL", 1, "6.4", "8.3", null, null, 1,
                        List.of(range(null, RangeAgeGroup.ALL, "g/dL", "6.4", "8.3", null, null)))),
                null);

        InvestigationMaster lftPanelMaster = seedInvestigation("LFT", "Liver Function Test (LFT)", bio, "Hepatic Panel",
                InvestigationType.PANEL, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Avoid hemolysis and protect from direct sunlight.",
                "Automated Clinical Chemistry", "4 Hours", false,
                TemplateType.MULTI_PARAMETER,
                List.of(
                        num("TBIL", "Total Bilirubin", "mg/dL", 2, "0.2", "1.2", null, "15.0", 1,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "0.2", "1.2", null, "15.0"))),
                        num("DBIL", "Direct Bilirubin", "mg/dL", 2, "0.0", "0.3", null, null, 2,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "0.0", "0.3", null, null))),
                        num("ALT", "ALT (SGPT)", "U/L", 1, "0", "45", null, "1000", 3,
                                List.of(range(null, RangeAgeGroup.ALL, "U/L", "0", "45", null, "1000"))),
                        num("AST", "AST (SGOT)", "U/L", 1, "0", "40", null, "1000", 4,
                                List.of(range(null, RangeAgeGroup.ALL, "U/L", "0", "40", null, "1000"))),
                        num("ALP", "Alkaline Phosphatase (ALP)", "U/L", 0, "40", "130", null, null, 5,
                                List.of(range(null, RangeAgeGroup.ALL, "U/L", "40", "130", null, null))),
                        num("ALB", "Albumin", "g/dL", 1, "3.5", "5.2", "1.5", null, 6,
                                List.of(range(null, RangeAgeGroup.ALL, "g/dL", "3.5", "5.2", "1.5", null))),
                        num("TPROT", "Total Protein", "g/dL", 1, "6.4", "8.3", null, null, 7,
                                List.of(range(null, RangeAgeGroup.ALL, "g/dL", "6.4", "8.3", null, null)))
                ),
                "Composite hepatic profile."
        );
        if (lftPanelMaster != null && panelService.getMasterPanel(lftPanelMaster.getId()) == null) {
            List<InvestigationMaster> lftChildren = List.of(tbil, dbil, alt, ast, alp, alb, tprot);
            List<PanelItemDto> items = new ArrayList<>();
            int idx = 1;
            for (InvestigationMaster child : lftChildren) {
                if (child == null) continue;
                items.add(PanelItemDto.builder()
                        .childMasterInvestigationId(child.getId())
                        .displayOrder(idx++)
                        .mandatoryInPanel(true)
                        .independentlyOrderable(true)
                        .build());
            }
            panelService.saveMasterPanel(lftPanelMaster.getId(), InvestigationPanelDto.builder()
                    .name("Liver Function Test Panel")
                    .description("Includes Bilirubin, Transaminases, ALP and Serum Proteins")
                    .allowIndividualOrder(true)
                    .items(items)
                    .build());
        }

        // 8. Kidney Function Test
        seedInvestigation("KFT", "Kidney Function Test (KFT / RFT)", bio, "Renal Panel",
                InvestigationType.PANEL, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Separate serum within 2 hours.",
                "Automated Clinical Chemistry & ISE", "4 Hours", false,
                TemplateType.MULTI_PARAMETER,
                List.of(
                        num("UREA", "Blood Urea", "mg/dL", 1, "15", "40", null, "150", 1,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "15", "40", null, "150"))),
                        num("CREAT", "Serum Creatinine", "mg/dL", 2, "0.6", "1.3", null, "5.0", 2,
                                List.of(
                                        range(Gender.MALE, RangeAgeGroup.ADULT, "mg/dL", "0.7", "1.3", null, "5.0"),
                                        range(Gender.FEMALE, RangeAgeGroup.ADULT, "mg/dL", "0.6", "1.1", null, "5.0")
                                )),
                        num("URIC", "Serum Uric Acid", "mg/dL", 1, "3.4", "7.0", null, null, 3,
                                List.of(range(null, RangeAgeGroup.ALL, "mg/dL", "3.4", "7.0", null, null))),
                        num("NA", "Serum Sodium (Na+)", "mmol/L", 0, "135", "145", "120", "160", 4,
                                List.of(range(null, RangeAgeGroup.ALL, "mmol/L", "135", "145", "120", "160"))),
                        num("K", "Serum Potassium (K+)", "mmol/L", 1, "3.5", "5.1", "2.5", "6.5", 5,
                                List.of(range(null, RangeAgeGroup.ALL, "mmol/L", "3.5", "5.1", "2.5", "6.5")))
                ),
                "Renal profile with electrolytes."
        );

        // 9. Thyroid Profile
        seedInvestigation("THYROID", "Thyroid Profile (T3, T4, TSH)", immuno, "Endocrinology",
                InvestigationType.PANEL, "Serum", "Gold/Yellow SST (3.5 mL)", "#eab308",
                "Early morning sample preferred. Note biotin supplement history.",
                "Chemiluminescent Immunoassay (CLIA)", "6 Hours", false,
                TemplateType.MULTI_PARAMETER,
                List.of(
                        num("T3", "Total Triiodothyronine (T3)", "ng/dL", 1, "80", "200", null, null, 1,
                                List.of(range(null, RangeAgeGroup.ALL, "ng/dL", "80", "200", null, null))),
                        num("T4", "Total Thyroxine (T4)", "ug/dL", 2, "4.5", "12.0", null, null, 2,
                                List.of(range(null, RangeAgeGroup.ALL, "ug/dL", "4.5", "12.0", null, null))),
                        num("TSH", "TSH (Ultrasensitive)", "uIU/mL", 3, "0.40", "4.20", "0.05", "50.0", 3,
                                List.of(range(null, RangeAgeGroup.ALL, "uIU/mL", "0.40", "4.20", "0.05", "50.0")))
                ),
                "Interpret with pregnancy trimester cutoffs if applicable."
        );

        // 10. Urine Routine
        seedInvestigation("URINE_ROUTINE", "Urine Routine & Microscopy", clin, "Urinalysis",
                InvestigationType.PANEL, "Random Midstream Urine", "Sterile Urine Container (20 mL)", "#f59e0b",
                "Midstream clean-catch specimen; examine within 1 hour of collection.",
                "Dipstick Strip + Brightfield Microscopy", "2 Hours", false,
                TemplateType.QUALITATIVE,
                List.of(
                        dropdown("U_COLOR", "Color", 1, List.of(
                                opt("Pale Yellow", "Pale Yellow", false, true, 1),
                                opt("Dark Yellow", "Dark Yellow", true, false, 2),
                                opt("Amber", "Amber", true, false, 3),
                                opt("Red / Blood Tinged", "Red / Blood Tinged", true, false, 4)
                        )),
                        dropdown("U_APP", "Appearance", 2, List.of(
                                opt("Clear", "Clear", false, true, 1),
                                opt("Slightly Turbid", "Slightly Turbid", true, false, 2),
                                opt("Turbid", "Turbid", true, false, 3)
                        )),
                        num("U_PH", "pH", "pH units", 1, "4.5", "8.0", null, null, 3,
                                List.of(range(null, RangeAgeGroup.ALL, "pH units", "4.5", "8.0", null, null))),
                        num("U_SG", "Specific Gravity", "", 3, "1.005", "1.030", null, null, 4,
                                List.of(range(null, RangeAgeGroup.ALL, "", "1.005", "1.030", null, null))),
                        qual("U_PROT", "Urine Protein", ParameterResultType.PRESENT_ABSENT, "Absent", 5),
                        qual("U_GLUC", "Urine Sugar (Glucose)", ParameterResultType.PRESENT_ABSENT, "Absent", 6),
                        qual("U_KET", "Ketone Bodies", ParameterResultType.POSITIVE_NEGATIVE, "Negative", 7),
                        textParam("U_PUS", "Pus Cells (WBC)", "/HPF", "0-5 /HPF", 8),
                        textParam("U_RBC", "Red Blood Cells", "/HPF", "Nil", 9),
                        narrative("U_REM", "Microscopic Remarks", 10)
                ),
                "Complete urinalysis."
        );

        // 11. Stool Routine
        seedInvestigation("STOOL_ROUTINE", "Stool Routine & Microscopy", clin, "Stool Examination",
                InvestigationType.PANEL, "Fresh Stool Specimen", "Clean Wide-Mouth Container", "#d97706",
                "Avoid urine contamination; deliver fresh sample within 1 hour.",
                "Macroscopic + Saline/Iodine Wet Mount", "3 Hours", false,
                TemplateType.STRUCTURED_OBSERVATION,
                List.of(
                        dropdown("ST_CONS", "Consistency", 1, List.of(
                                opt("Formed", "Formed", false, true, 1),
                                opt("Soft", "Soft", false, false, 2),
                                opt("Loose / Semi-formed", "Loose / Semi-formed", true, false, 3),
                                opt("Watery", "Watery", true, false, 4)
                        )),
                        qual("ST_OB", "Occult Blood", ParameterResultType.POSITIVE_NEGATIVE, "Negative", 2),
                        qual("ST_OVA", "Ova & Cysts", ParameterResultType.PRESENT_ABSENT, "Absent", 3),
                        qual("ST_MUC", "Mucus", ParameterResultType.PRESENT_ABSENT, "Absent", 4),
                        narrative("ST_MICRO", "Microscopic Findings", 5)
                ),
                "Fresh stool examination."
        );

        // 12. Blood Culture & Sensitivity
        String csSchema = "[{\"key\":\"organism\",\"label\":\"Isolated Organism\",\"type\":\"text\"},"
                + "{\"key\":\"antibiotic\",\"label\":\"Antimicrobial Agent\",\"type\":\"text\"},"
                + "{\"key\":\"mic\",\"label\":\"MIC / Zone (mm)\",\"type\":\"text\"},"
                + "{\"key\":\"sensitivity\",\"label\":\"Interpretation\",\"type\":\"select\",\"options\":[\"S - Sensitive\",\"I - Intermediate\",\"R - Resistant\"]}]";
        seedInvestigation("BLOOD_CULTURE", "Blood Culture & Antimicrobial Sensitivity", micro, "Bacteriology",
                InvestigationType.PANEL, "Whole Blood (Aerobic/Anaerobic)", "Automated Blood Culture Bottle", "#dc2626",
                "Strict aseptic venipuncture prior to antibiotic administration if possible.",
                "Automated Continuous Monitoring + VITEK / Kirby-Bauer", "48-120 Hours", false,
                TemplateType.CULTURE_SENSITIVITY,
                List.of(
                        textParam("BC_GRAM", "Direct Gram Stain Observation", "", "No organisms seen", 1),
                        dropdown("BC_GROWTH", "Culture Growth Status", 2, List.of(
                                opt("No growth after 48 hours of aerobic incubation", "No growth after 48 hours", false, true, 1),
                                opt("Significant bacterial growth isolated", "Organism isolated", true, false, 2),
                                opt("Skin flora contamination suspected", "Possible contaminant", true, false, 3)
                        )),
                        repeating("BC_AST", "Organism & Antimicrobial Susceptibility", csSchema, 3),
                        narrative("BC_COMMENT", "Microbiologist Interpretation & Comments", 4)
                ),
                "Final culture verified after 5 days incubation if initially negative."
        );

        seedFromExternalCatalogue(cats, csSchema);
    }

    private void seedFromExternalCatalogue(Map<String, LabCategory> cats, String csSchema) {
        ClassPathResource res = new ClassPathResource("seed/lab_master_catalogue.json");
        if (!res.exists()) {
            log.debug("No external seed/lab_master_catalogue.json found; skipping extended seed.");
            return;
        }
        try (InputStream is = res.getInputStream()) {
            JsonNode root = objectMapper.readTree(is);
            if (!root.isArray()) return;
            int count = 0;
            for (JsonNode item : root) {
                String code = item.path("code").asText("").trim();
                String name = item.path("name").asText("").trim();
                if (code.isEmpty() || name.isEmpty()) continue;

                LabCategory cat = cats.getOrDefault(item.path("categoryCode").asText("BIOCHEMISTRY"), cats.get("BIOCHEMISTRY"));
                InvestigationType invType = parseEnum(InvestigationType.class, item.path("investigationType").asText("SINGLE"), InvestigationType.SINGLE);
                TemplateType tplType = parseEnum(TemplateType.class, item.path("templateType").asText("SINGLE_VALUE"), TemplateType.SINGLE_VALUE);

                List<TemplateParameterDto> params = new ArrayList<>();
                JsonNode paramsNode = item.path("parameters");
                if (paramsNode.isArray()) {
                    int order = 0;
                    for (JsonNode pn : paramsNode) {
                        order++;
                        ParameterResultType rt = parseEnum(ParameterResultType.class, pn.path("resultType").asText("NUMERIC"), ParameterResultType.NUMERIC);
                        String pCode = pn.path("code").asText("P_" + order);
                        String pName = pn.path("name").asText(name);
                        String unit = pn.path("unit").asText("");
                        if (rt == ParameterResultType.DROPDOWN || rt == ParameterResultType.SINGLE_SELECT || rt == ParameterResultType.MULTI_SELECT) {
                            List<ParameterOptionDto> opts = new ArrayList<>();
                            int oi = 0;
                            for (JsonNode on : pn.path("options")) {
                                oi++;
                                opts.add(opt(on.path("value").asText(), on.path("label").asText(on.path("value").asText()),
                                        on.path("abnormal").asBoolean(false), on.path("def").asBoolean(false), oi));
                            }
                            TemplateParameterDto dto = dropdown(pCode, pName, order, opts);
                            dto.setResultType(rt);
                            params.add(dto);
                        } else if (rt == ParameterResultType.POSITIVE_NEGATIVE || rt == ParameterResultType.REACTIVE_NON_REACTIVE
                                || rt == ParameterResultType.PRESENT_ABSENT || rt == ParameterResultType.NORMAL_ABNORMAL
                                || rt == ParameterResultType.BOOLEAN) {
                            params.add(qual(pCode, pName, rt, pn.path("normalVal").asText("Negative"), order));
                        } else if (rt == ParameterResultType.TEXT) {
                            params.add(textParam(pCode, pName, unit, pn.path("defaultVal").asText(""), order));
                        } else if (rt == ParameterResultType.NARRATIVE || rt == ParameterResultType.STRUCTURED_OBSERVATION) {
                            TemplateParameterDto dto = narrative(pCode, pName, order);
                            dto.setResultType(rt);
                            params.add(dto);
                        } else if (rt == ParameterResultType.REPEATING_GROUP) {
                            String schema = pn.hasNonNull("schemaJson") ? pn.path("schemaJson").asText() : csSchema;
                            params.add(repeating(pCode, pName, schema, order));
                        } else {
                            int prec = pn.path("precision").asInt(1);
                            String critLow = pn.hasNonNull("critLow") ? pn.path("critLow").asText() : null;
                            String critHigh = pn.hasNonNull("critHigh") ? pn.path("critHigh").asText() : null;
                            List<ReferenceRangeDto> ranges = new ArrayList<>();
                            for (JsonNode rn : pn.path("ranges")) {
                                Gender g = rn.hasNonNull("gender") && !rn.path("gender").asText().isBlank()
                                        ? parseEnum(Gender.class, rn.path("gender").asText(), null) : null;
                                RangeAgeGroup ag = parseEnum(RangeAgeGroup.class, rn.path("ageGroup").asText("ALL"), RangeAgeGroup.ALL);
                                String rUnit = rn.hasNonNull("unit") ? rn.path("unit").asText() : unit;
                                String low = rn.hasNonNull("low") ? rn.path("low").asText() : null;
                                String high = rn.hasNonNull("high") ? rn.path("high").asText() : null;
                                String rCritLow = rn.hasNonNull("critLow") ? rn.path("critLow").asText() : critLow;
                                String rCritHigh = rn.hasNonNull("critHigh") ? rn.path("critHigh").asText() : critHigh;
                                ranges.add(range(g, ag, rUnit, low, high, rCritLow, rCritHigh));
                            }
                            TemplateParameterDto dto = num(pCode, pName, unit, prec, null, null, critLow, critHigh, order, ranges);
                            dto.setResultType(rt);
                            if (pn.hasNonNull("formula")) dto.setCalculationFormula(pn.path("formula").asText());
                            if (pn.hasNonNull("sectionGroup")) dto.setSectionGroup(pn.path("sectionGroup").asText());
                            params.add(dto);
                        }
                    }
                }

                seedInvestigation(
                        code, name, cat, item.path("subcategory").asText("General"),
                        invType, item.path("sampleType").asText("Serum"),
                        item.path("tubeName").asText("Gold/Yellow SST (3.5 mL)"),
                        item.path("tubeColor").asText("#eab308"),
                        item.path("collectionInstructions").asText("Standard clinical specimen collection."),
                        item.path("methodology").asText("Automated Clinical Analyzer"),
                        item.path("tat").asText("4 Hours"),
                        item.path("fasting").asBoolean(false),
                        tplType, params,
                        item.hasNonNull("footerNotes") ? item.path("footerNotes").asText() : null
                );
                count++;
            }
            log.info("Loaded {} central investigation definitions from seed/lab_master_catalogue.json", count);
        } catch (Exception e) {
            log.warn("Could not seed from lab_master_catalogue.json: {}", e.getMessage());
        }
    }

    private <E extends Enum<E>> E parseEnum(Class<E> enumCls, String raw, E fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Enum.valueOf(enumCls, raw.trim().toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            return fallback;
        }
    }

    private InvestigationMaster seedInvestigation(String code, String name, LabCategory category, String subcategory,
                                                InvestigationType type, String sampleType, String tubeName, String tubeColor,
                                                String collectionInstructions, String method, String tat, boolean fasting,
                                                TemplateType tplType, List<TemplateParameterDto> params, String footerNotes) {
        Optional<InvestigationMaster> existing = masterRepository.findByCode(code);
        InvestigationMaster master;
        if (existing.isPresent()) {
            master = existing.get();
        } else {
            master = masterRepository.save(InvestigationMaster.builder()
                    .code(code)
                    .name(name)
                    .category(category)
                    .subcategory(subcategory)
                    .description("Demonstration seeded central master investigation for " + name)
                    .investigationType(type)
                    .sampleType(sampleType)
                    .tubeName(tubeName)
                    .tubeColor(tubeColor)
                    .specimenRequirements(sampleType + " in " + tubeName)
                    .collectionInstructions(collectionInstructions)
                    .processingMethodology(method)
                    .defaultTurnaroundTime(tat)
                    .fastingRequired(fasting)
                    .status(MasterInvestigationStatus.PUBLISHED)
                    .publishedAt(LocalDateTime.now())
                    .build());
        }

        if (templateRepository.findByMasterInvestigationIdAndActiveTrue(master.getId()).isEmpty()
                && params != null && !params.isEmpty()) {
            TemplateVersionDto draft = templateService.saveDraftForOwner(null, master, null, TemplateVersionDto.builder()
                    .templateName(name + " Report Template")
                    .templateType(tplType)
                    .effectiveDate(LocalDate.now())
                    .changeDescription("Initial demonstration v1 template")
                    .footerNotes(footerNotes != null ? footerNotes
                            : "Demo reference data — verify clinically before diagnostic reporting.")
                    .parameters(params)
                    .build());
            templateService.publishVersion(draft.getId(), null, "Initial demonstration publish");
        }
        return master;
    }

    private TemplateParameterDto num(String code, String name, String unit, int precision,
                                     String low, String high, String critLow, String critHigh,
                                     int order, List<ReferenceRangeDto> ranges) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .resultType(ParameterResultType.NUMERIC)
                .unit(unit)
                .decimalPrecision(precision)
                .criticalLow(critLow != null ? new BigDecimal(critLow) : null)
                .criticalHigh(critHigh != null ? new BigDecimal(critHigh) : null)
                .mandatory(true)
                .reportVisible(true)
                .displayOrder(order)
                .referenceRanges(ranges)
                .build();
    }

    private TemplateParameterDto dropdown(String code, String name, int order, List<ParameterOptionDto> options) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .resultType(ParameterResultType.DROPDOWN)
                .mandatory(true)
                .reportVisible(true)
                .displayOrder(order)
                .options(options)
                .build();
    }

    private TemplateParameterDto qual(String code, String name, ParameterResultType type, String normalVal, int order) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .resultType(type)
                .mandatory(true)
                .reportVisible(true)
                .displayOrder(order)
                .referenceRanges(List.of(ReferenceRangeDto.builder()
                        .ageGroup(RangeAgeGroup.ALL)
                        .qualitativeNormal(normalVal)
                        .displayText(normalVal)
                        .demoDefault(true)
                        .active(true)
                        .build()))
                .build();
    }

    private TemplateParameterDto textParam(String code, String name, String unit, String defaultVal, int order) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .resultType(ParameterResultType.TEXT)
                .unit(unit)
                .defaultValue(defaultVal)
                .mandatory(false)
                .reportVisible(true)
                .displayOrder(order)
                .build();
    }

    private TemplateParameterDto narrative(String code, String name, int order) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .resultType(ParameterResultType.NARRATIVE)
                .mandatory(false)
                .reportVisible(true)
                .displayOrder(order)
                .build();
    }

    private TemplateParameterDto repeating(String code, String name, String schemaJson, int order) {
        return TemplateParameterDto.builder()
                .parameterCode(code)
                .parameterName(name)
                .resultType(ParameterResultType.REPEATING_GROUP)
                .structureConfigJson(schemaJson)
                .mandatory(false)
                .reportVisible(true)
                .displayOrder(order)
                .build();
    }

    private ParameterOptionDto opt(String value, String label, boolean abnormal, boolean def, int order) {
        return ParameterOptionDto.builder()
                .optionValue(value)
                .optionLabel(label)
                .abnormal(abnormal)
                .defaultSelected(def)
                .displayOrder(order)
                .build();
    }

    private ReferenceRangeDto range(Gender gender, RangeAgeGroup ageGroup, String unit,
                                    String low, String high, String critLow, String critHigh) {
        String text = (low != null && high != null) ? (low + " - " + high + (unit != null && !unit.isBlank() ? " " + unit : "")) : null;
        return ReferenceRangeDto.builder()
                .gender(gender)
                .ageGroup(ageGroup != null ? ageGroup : RangeAgeGroup.ALL)
                .unit(unit)
                .lowValue(low != null ? new BigDecimal(low) : null)
                .highValue(high != null ? new BigDecimal(high) : null)
                .criticalLow(critLow != null ? new BigDecimal(critLow) : null)
                .criticalHigh(critHigh != null ? new BigDecimal(critHigh) : null)
                .displayText(text)
                .demoDefault(true)
                .active(true)
                .build();
    }
}
