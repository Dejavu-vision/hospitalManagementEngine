package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.ResolvedRangeResponse;
import com.curamatrix.hsm.entity.ParameterOption;
import com.curamatrix.hsm.entity.ReferenceRange;
import com.curamatrix.hsm.entity.TemplateParameter;
import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.RangeAgeGroup;
import com.curamatrix.hsm.enums.ResultFlag;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Context-aware clinical reference range resolver and abnormal/critical result evaluator.
 * Selects the most specific validated range (hospital override > template default,
 * gender match > any, age-days/age-group match > all, method/unit match > general)
 * without hardcoding medical limits in source code.
 */
@Component
public class ReferenceRangeResolver {

    public ReferenceRange selectBestRange(List<ReferenceRange> candidates,
                                          Gender patientGender,
                                          Integer ageDays,
                                          String methodName,
                                          String unit) {
        if (candidates == null || candidates.isEmpty()) return null;

        RangeAgeGroup ageGroup = classifyAgeGroup(ageDays);

        return candidates.stream()
                .filter(ReferenceRange::isActive)
                .filter(r -> r.getGender() == null || r.getGender() == patientGender)
                .filter(r -> matchesAge(r, ageDays, ageGroup))
                .filter(r -> r.getMethodName() == null || r.getMethodName().isBlank()
                        || (methodName != null && r.getMethodName().equalsIgnoreCase(methodName.trim())))
                .filter(r -> r.getUnit() == null || r.getUnit().isBlank()
                        || (unit != null && r.getUnit().equalsIgnoreCase(unit.trim())))
                .max(Comparator.comparingInt(r -> specificityScore(r, patientGender, ageDays, methodName, unit)))
                .orElse(null);
    }

    public ResolvedRangeResponse evaluate(TemplateParameter param,
                                          List<ReferenceRange> candidates,
                                          Gender patientGender,
                                          Integer ageDays,
                                          String methodName,
                                          String rawValue) {
        String unit = param != null ? param.getUnit() : null;
        String code = param != null ? param.getParameterCode() : null;
        ReferenceRange best = selectBestRange(candidates, patientGender, ageDays, methodName, unit);

        BigDecimal low = best != null ? best.getLowValue() : null;
        BigDecimal high = best != null ? best.getHighValue() : null;
        BigDecimal critLow = best != null && best.getCriticalLow() != null
                ? best.getCriticalLow()
                : (param != null ? param.getCriticalLow() : null);
        BigDecimal critHigh = best != null && best.getCriticalHigh() != null
                ? best.getCriticalHigh()
                : (param != null ? param.getCriticalHigh() : null);

        String displayText = formatDisplayText(best, low, high, best != null && best.getUnit() != null ? best.getUnit() : unit);
        ResultFlag flag = computeFlag(param, best, low, high, critLow, critHigh, rawValue);
        boolean critical = flag == ResultFlag.CRITICAL_LOW || flag == ResultFlag.CRITICAL_HIGH;

        return ResolvedRangeResponse.builder()
                .rangeId(best != null ? best.getId() : null)
                .parameterCode(code)
                .lowValue(low)
                .highValue(high)
                .criticalLow(critLow)
                .criticalHigh(critHigh)
                .qualitativeNormal(best != null ? best.getQualitativeNormal() : null)
                .unit(best != null && best.getUnit() != null ? best.getUnit() : unit)
                .displayText(displayText)
                .matchBasis(best != null ? buildMatchBasis(best) : "Default Parameter Limits")
                .flag(flag)
                .critical(critical)
                .build();
    }

    private ResultFlag computeFlag(TemplateParameter param,
                                   ReferenceRange range,
                                   BigDecimal low,
                                   BigDecimal high,
                                   BigDecimal critLow,
                                   BigDecimal critHigh,
                                   String rawValue) {
        if (rawValue == null || rawValue.trim().isEmpty()) {
            return ResultFlag.NORMAL;
        }
        String trimmed = rawValue.trim();
        ParameterResultType type = param != null ? param.getResultType() : ParameterResultType.NUMERIC;

        if (type == ParameterResultType.NUMERIC
                || type == ParameterResultType.DECIMAL
                || type == ParameterResultType.WHOLE_NUMBER) {
            try {
                BigDecimal val = new BigDecimal(trimmed);
                if (critLow != null && val.compareTo(critLow) <= 0) return ResultFlag.CRITICAL_LOW;
                if (critHigh != null && val.compareTo(critHigh) >= 0) return ResultFlag.CRITICAL_HIGH;
                if (low != null && val.compareTo(low) < 0) return ResultFlag.LOW;
                if (high != null && val.compareTo(high) > 0) return ResultFlag.HIGH;
                return ResultFlag.NORMAL;
            } catch (NumberFormatException ignored) {
                return ResultFlag.NORMAL;
            }
        }

        if ((type == ParameterResultType.DROPDOWN
                || type == ParameterResultType.SINGLE_SELECT
                || type == ParameterResultType.MULTI_SELECT)
                && param != null && param.getOptions() != null) {
            for (String token : trimmed.split("\\s*,\\s*")) {
                for (ParameterOption opt : param.getOptions()) {
                    if (token.equalsIgnoreCase(opt.getOptionValue()) || token.equalsIgnoreCase(opt.getOptionLabel())) {
                        if (opt.isAbnormal()) return ResultFlag.ABNORMAL;
                    }
                }
            }
            return ResultFlag.NORMAL;
        }

        if (range != null && range.getQualitativeNormal() != null && !range.getQualitativeNormal().isBlank()) {
            return trimmed.equalsIgnoreCase(range.getQualitativeNormal().trim())
                    ? ResultFlag.NORMAL
                    : ResultFlag.ABNORMAL;
        }

        if (type == ParameterResultType.POSITIVE_NEGATIVE) {
            return trimmed.equalsIgnoreCase("POSITIVE") ? ResultFlag.ABNORMAL : ResultFlag.NORMAL;
        }
        if (type == ParameterResultType.REACTIVE_NON_REACTIVE) {
            return trimmed.equalsIgnoreCase("REACTIVE") ? ResultFlag.ABNORMAL : ResultFlag.NORMAL;
        }
        if (type == ParameterResultType.PRESENT_ABSENT) {
            return trimmed.equalsIgnoreCase("PRESENT") ? ResultFlag.ABNORMAL : ResultFlag.NORMAL;
        }
        if (type == ParameterResultType.NORMAL_ABNORMAL) {
            return trimmed.equalsIgnoreCase("ABNORMAL") ? ResultFlag.ABNORMAL : ResultFlag.NORMAL;
        }
        if (type == ParameterResultType.BOOLEAN) {
            return trimmed.equalsIgnoreCase("YES") || trimmed.equalsIgnoreCase("TRUE")
                    ? ResultFlag.ABNORMAL : ResultFlag.NORMAL;
        }
        return ResultFlag.NORMAL;
    }

    private boolean matchesAge(ReferenceRange r, Integer ageDays, RangeAgeGroup patientGroup) {
        if (ageDays == null) {
            return r.getAgeGroup() == null || r.getAgeGroup() == RangeAgeGroup.ALL;
        }
        if (r.getAgeMinDays() != null && ageDays < r.getAgeMinDays()) return false;
        if (r.getAgeMaxDays() != null && ageDays > r.getAgeMaxDays()) return false;
        if (r.getAgeMinDays() == null && r.getAgeMaxDays() == null) {
            return r.getAgeGroup() == null || r.getAgeGroup() == RangeAgeGroup.ALL || r.getAgeGroup() == patientGroup;
        }
        return true;
    }

    private int specificityScore(ReferenceRange r, Gender g, Integer ageDays, String method, String unit) {
        int score = 0;
        if (r.getTenantId() != null) score += 1000;
        if (g != null && r.getGender() == g) score += 100;
        if (ageDays != null && (r.getAgeMinDays() != null || r.getAgeMaxDays() != null)) score += 60;
        else if (r.getAgeGroup() != null && r.getAgeGroup() != RangeAgeGroup.ALL) score += 40;
        if (method != null && r.getMethodName() != null && r.getMethodName().equalsIgnoreCase(method.trim())) score += 20;
        if (unit != null && r.getUnit() != null && r.getUnit().equalsIgnoreCase(unit.trim())) score += 10;
        return score;
    }

    private RangeAgeGroup classifyAgeGroup(Integer ageDays) {
        if (ageDays == null) return RangeAgeGroup.ALL;
        if (ageDays <= 28) return RangeAgeGroup.NEONATE;
        if (ageDays <= 365) return RangeAgeGroup.INFANT;
        if (ageDays < 18 * 365) return RangeAgeGroup.PEDIATRIC;
        if (ageDays >= 65 * 365) return RangeAgeGroup.GERIATRIC;
        return RangeAgeGroup.ADULT;
    }

    private String formatDisplayText(ReferenceRange r, BigDecimal low, BigDecimal high, String unit) {
        if (r != null && r.getDisplayText() != null && !r.getDisplayText().isBlank()) {
            return r.getDisplayText();
        }
        if (r != null && r.getQualitativeNormal() != null && !r.getQualitativeNormal().isBlank()) {
            return r.getQualitativeNormal();
        }
        if (low != null && high != null) {
            String u = (unit != null && !unit.isBlank()) ? " " + unit : "";
            return low.stripTrailingZeros().toPlainString() + " - " + high.stripTrailingZeros().toPlainString() + u;
        }
        return "";
    }

    private String buildMatchBasis(ReferenceRange r) {
        StringBuilder sb = new StringBuilder();
        sb.append(r.getTenantId() != null ? "Hospital" : "Master");
        sb.append(" · ").append(r.getGender() != null ? r.getGender().name() : "All Genders");
        if (r.getAgeGroup() != null && r.getAgeGroup() != RangeAgeGroup.ALL) {
            sb.append(" · ").append(r.getAgeGroup().name());
        }
        if (r.getMethodName() != null && !r.getMethodName().isBlank()) {
            sb.append(" · ").append(r.getMethodName());
        }
        return sb.toString();
    }

    public boolean sameRangeKey(ReferenceRange a, ReferenceRange b) {
        return Objects.equals(a.getGender(), b.getGender())
                && Objects.equals(a.getAgeGroup(), b.getAgeGroup())
                && Objects.equals(a.getAgeMinDays(), b.getAgeMinDays())
                && Objects.equals(a.getAgeMaxDays(), b.getAgeMaxDays())
                && Objects.equals(a.getMethodName(), b.getMethodName());
    }
}
