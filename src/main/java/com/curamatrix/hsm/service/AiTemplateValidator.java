package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.ParameterOptionDto;
import com.curamatrix.hsm.dto.lab.ReferenceRangeDto;
import com.curamatrix.hsm.dto.lab.TemplateParameterDto;
import com.curamatrix.hsm.dto.lab.TemplateVersionDto;
import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.RangeAgeGroup;
import com.curamatrix.hsm.enums.TemplateProvenance;
import com.curamatrix.hsm.enums.TemplateType;
import com.curamatrix.hsm.exception.InvalidStateTransitionException;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Server-side schema and clinical-safety validator for AI-generated and document-extracted templates.
 * Ensures malformed AI output never persists and clinical reference ranges remain flagged unverified
 * until reviewed and signed off by an authorized laboratory professional.
 */
@Component
public class AiTemplateValidator {

    public List<String> validateAndNormalize(TemplateVersionDto draft, TemplateProvenance defaultProvenance, String defaultSourceRef) {
        if (draft == null) {
            throw new InvalidStateTransitionException("AI response produced an empty template payload.");
        }
        if (draft.getParameters() == null || draft.getParameters().isEmpty()) {
            throw new InvalidStateTransitionException("AI response must include at least one valid investigation parameter.");
        }

        List<String> warnings = new ArrayList<>();
        if (draft.getTemplateType() == null) {
            draft.setTemplateType(TemplateType.MULTI_PARAMETER);
        }

        Set<String> seenCodes = new HashSet<>();
        List<TemplateParameterDto> cleanParams = new ArrayList<>();
        int order = 0;

        for (TemplateParameterDto p : draft.getParameters()) {
            order++;
            if (p == null || p.getParameterName() == null || p.getParameterName().isBlank()) {
                throw new InvalidStateTransitionException("AI generated a parameter with a missing name at position " + order);
            }
            String cleanName = p.getParameterName().trim();
            String rawCode = (p.getParameterCode() != null && !p.getParameterCode().isBlank())
                    ? p.getParameterCode()
                    : cleanName;
            String baseCode = rawCode.trim().toUpperCase().replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
            if (baseCode.isEmpty()) baseCode = "PARAM_" + order;
            String uniqueCode = baseCode;
            int suffix = 2;
            while (seenCodes.contains(uniqueCode)) {
                uniqueCode = baseCode + "_" + suffix++;
            }
            seenCodes.add(uniqueCode);

            ParameterResultType rType = p.getResultType() != null ? p.getResultType() : ParameterResultType.NUMERIC;
            int precision = p.getDecimalPrecision() != null ? Math.max(0, Math.min(6, p.getDecimalPrecision())) : 2;
            if (rType == ParameterResultType.WHOLE_NUMBER) precision = 0;

            if (p.getMinPermitted() != null && p.getMaxPermitted() != null
                    && p.getMinPermitted().compareTo(p.getMaxPermitted()) > 0) {
                warnings.add("Swapped inverted min/max input limits on parameter '" + cleanName + "'.");
                var tmp = p.getMinPermitted();
                p.setMinPermitted(p.getMaxPermitted());
                p.setMaxPermitted(tmp);
            }

            if (rType == ParameterResultType.DROPDOWN
                    || rType == ParameterResultType.SINGLE_SELECT
                    || rType == ParameterResultType.MULTI_SELECT) {
                List<ParameterOptionDto> validOpts = new ArrayList<>();
                if (p.getOptions() != null) {
                    int oi = 0;
                    for (ParameterOptionDto o : p.getOptions()) {
                        if (o == null) continue;
                        String val = o.getOptionValue() != null ? o.getOptionValue().trim() : null;
                        String lbl = o.getOptionLabel() != null ? o.getOptionLabel().trim() : val;
                        if (val == null || val.isBlank()) val = lbl;
                        if (val != null && !val.isBlank()) {
                            oi++;
                            validOpts.add(ParameterOptionDto.builder()
                                    .optionValue(val)
                                    .optionLabel(lbl != null && !lbl.isBlank() ? lbl : val)
                                    .abnormal(o.isAbnormal())
                                    .defaultSelected(o.isDefaultSelected())
                                    .displayOrder(oi)
                                    .build());
                        }
                    }
                }
                if (validOpts.isEmpty()) {
                    warnings.add("Choice parameter '" + cleanName + "' had no options; converted to TEXT or add options in Review.");
                }
                p.setOptions(validOpts);
            }

            TemplateProvenance prov = p.getProvenance() != null ? p.getProvenance() : defaultProvenance;
            String srcRef = p.getSourceReference() != null ? p.getSourceReference() : defaultSourceRef;

            List<ReferenceRangeDto> cleanRanges = new ArrayList<>();
            if (p.getReferenceRanges() != null) {
                for (ReferenceRangeDto r : p.getReferenceRanges()) {
                    if (r == null) continue;
                    if (r.getLowValue() != null && r.getHighValue() != null
                            && r.getLowValue().compareTo(r.getHighValue()) > 0) {
                        warnings.add("Ignored invalid reference interval on '" + cleanName + "' where low > high.");
                        continue;
                    }
                    // Clinical safety guard: never mark AI or newly extracted ranges as verified automatically
                    TemplateProvenance rProv = r.getProvenance() != null ? r.getProvenance() : prov;
                    boolean verified = (rProv == TemplateProvenance.MANUAL) && r.isVerifiedByProfessional();
                    cleanRanges.add(ReferenceRangeDto.builder()
                            .parameterCode(uniqueCode)
                            .gender(r.getGender())
                            .ageGroup(r.getAgeGroup() != null ? r.getAgeGroup() : RangeAgeGroup.ALL)
                            .ageMinDays(r.getAgeMinDays())
                            .ageMaxDays(r.getAgeMaxDays())
                            .methodName(r.getMethodName())
                            .unit(r.getUnit() != null ? r.getUnit() : p.getUnit())
                            .lowValue(r.getLowValue())
                            .highValue(r.getHighValue())
                            .criticalLow(r.getCriticalLow())
                            .criticalHigh(r.getCriticalHigh())
                            .qualitativeNormal(r.getQualitativeNormal())
                            .displayText(r.getDisplayText())
                            .demoDefault(false)
                            .provenance(rProv)
                            .sourceReference(r.getSourceReference() != null ? r.getSourceReference() : srcRef)
                            .verifiedByProfessional(verified)
                            .verificationNotes(r.getVerificationNotes() != null ? r.getVerificationNotes()
                                    : "Requires clinical verification before publishing.")
                            .active(true)
                            .build());
                }
            }

            if ((rType == ParameterResultType.NUMERIC || rType == ParameterResultType.DECIMAL || rType == ParameterResultType.WHOLE_NUMBER)
                    && (p.getUnit() == null || p.getUnit().isBlank())) {
                warnings.add("Parameter '" + cleanName + "' is numeric but missing a measurement unit.");
            }
            if ((rType == ParameterResultType.NUMERIC || rType == ParameterResultType.DECIMAL || rType == ParameterResultType.WHOLE_NUMBER)
                    && cleanRanges.isEmpty()) {
                warnings.add("Reference range missing for '" + cleanName + "' — configure clinically verified range before publishing.");
            }

            cleanParams.add(TemplateParameterDto.builder()
                    .parameterCode(uniqueCode)
                    .parameterName(cleanName)
                    .description(p.getDescription())
                    .resultType(rType)
                    .unit(p.getUnit())
                    .decimalPrecision(precision)
                    .minPermitted(p.getMinPermitted())
                    .maxPermitted(p.getMaxPermitted())
                    .criticalLow(p.getCriticalLow())
                    .criticalHigh(p.getCriticalHigh())
                    .mandatory(p.isMandatory())
                    .reportVisible(p.isReportVisible())
                    .displayOrder(p.getDisplayOrder() != null ? p.getDisplayOrder() : order)
                    .defaultValue(p.getDefaultValue())
                    .interpretationInstructions(p.getInterpretationInstructions())
                    .calculationFormula(p.getCalculationFormula())
                    .structureConfigJson(p.getStructureConfigJson())
                    .sectionGroup(p.getSectionGroup())
                    .provenance(prov)
                    .sourceReference(srcRef)
                    .extractionWarning(p.getExtractionWarning())
                    .options(p.getOptions() != null ? p.getOptions() : List.of())
                    .referenceRanges(cleanRanges)
                    .build());
        }

        draft.setParameters(cleanParams);
        return warnings;
    }
}
