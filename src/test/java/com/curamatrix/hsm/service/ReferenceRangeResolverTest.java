package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.lab.ResolvedRangeResponse;
import com.curamatrix.hsm.entity.ParameterOption;
import com.curamatrix.hsm.entity.ReferenceRange;
import com.curamatrix.hsm.entity.TemplateParameter;
import com.curamatrix.hsm.enums.Gender;
import com.curamatrix.hsm.enums.ParameterResultType;
import com.curamatrix.hsm.enums.RangeAgeGroup;
import com.curamatrix.hsm.enums.ResultFlag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReferenceRangeResolverTest {

    private final ReferenceRangeResolver resolver = new ReferenceRangeResolver();

    @Test
    void selectsMostSpecificGenderAgeAndTenantOverride() {
        TemplateParameter hb = TemplateParameter.builder()
                .parameterCode("HB")
                .parameterName("Hemoglobin")
                .resultType(ParameterResultType.NUMERIC)
                .unit("g/dL")
                .build();

        ReferenceRange globalMale = ReferenceRange.builder()
                .id(1L).tenantId(null).parameterCode("HB")
                .gender(Gender.MALE).ageGroup(RangeAgeGroup.ADULT).unit("g/dL")
                .lowValue(new BigDecimal("13.0")).highValue(new BigDecimal("17.0"))
                .active(true).build();

        ReferenceRange globalFemale = ReferenceRange.builder()
                .id(2L).tenantId(null).parameterCode("HB")
                .gender(Gender.FEMALE).ageGroup(RangeAgeGroup.ADULT).unit("g/dL")
                .lowValue(new BigDecimal("12.0")).highValue(new BigDecimal("15.5"))
                .active(true).build();

        ReferenceRange hospFemale = ReferenceRange.builder()
                .id(3L).tenantId(42L).parameterCode("HB")
                .gender(Gender.FEMALE).ageGroup(RangeAgeGroup.ADULT).unit("g/dL")
                .lowValue(new BigDecimal("11.8")).highValue(new BigDecimal("15.2"))
                .criticalLow(new BigDecimal("6.5")).criticalHigh(new BigDecimal("19.5"))
                .active(true).build();

        ReferenceRange pediatric = ReferenceRange.builder()
                .id(4L).tenantId(null).parameterCode("HB")
                .gender(null).ageGroup(RangeAgeGroup.PEDIATRIC).unit("g/dL")
                .lowValue(new BigDecimal("11.0")).highValue(new BigDecimal("14.0"))
                .active(true).build();

        List<ReferenceRange> all = List.of(globalMale, globalFemale, hospFemale, pediatric);

        // Female adult (30y = 10950 days) -> must select hospital female override id=3
        ResolvedRangeResponse femaleNormal = resolver.evaluate(hb, all, Gender.FEMALE, 10950, null, "12.5");
        assertEquals(3L, femaleNormal.getRangeId());
        assertEquals(ResultFlag.NORMAL, femaleNormal.getFlag());
        assertFalse(femaleNormal.isCritical());

        // Female critical low
        ResolvedRangeResponse femaleCrit = resolver.evaluate(hb, all, Gender.FEMALE, 10950, null, "6.0");
        assertEquals(ResultFlag.CRITICAL_LOW, femaleCrit.getFlag());
        assertTrue(femaleCrit.isCritical());

        // Pediatric (5y = 1825 days)
        ResolvedRangeResponse pedsHigh = resolver.evaluate(hb, all, Gender.MALE, 1825, null, "15.0");
        assertEquals(4L, pedsHigh.getRangeId());
        assertEquals(ResultFlag.HIGH, pedsHigh.getFlag());
    }

    @Test
    void evaluatesQualitativeAndDropdownTypesAccurately() {
        TemplateParameter posNeg = TemplateParameter.builder()
                .parameterCode("U_KET")
                .resultType(ParameterResultType.POSITIVE_NEGATIVE)
                .build();

        assertEquals(ResultFlag.NORMAL, resolver.evaluate(posNeg, List.of(), null, null, null, "Negative").getFlag());
        assertEquals(ResultFlag.ABNORMAL, resolver.evaluate(posNeg, List.of(), null, null, null, "Positive").getFlag());

        TemplateParameter dropdown = TemplateParameter.builder()
                .parameterCode("U_COLOR")
                .resultType(ParameterResultType.DROPDOWN)
                .options(List.of(
                        ParameterOption.builder().optionValue("Pale Yellow").optionLabel("Pale Yellow").abnormal(false).build(),
                        ParameterOption.builder().optionValue("Blood Tinged").optionLabel("Blood Tinged").abnormal(true).build()
                ))
                .build();

        assertEquals(ResultFlag.NORMAL, resolver.evaluate(dropdown, List.of(), null, null, null, "Pale Yellow").getFlag());
        assertEquals(ResultFlag.ABNORMAL, resolver.evaluate(dropdown, List.of(), null, null, null, "Blood Tinged").getFlag());
    }
}
