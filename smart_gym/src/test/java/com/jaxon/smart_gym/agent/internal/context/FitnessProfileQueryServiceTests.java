package com.jaxon.smart_gym.agent.internal.context;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.ArgumentCaptor;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.profile.internal.dto.MemberProfileView;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.entity.*;
import com.jaxon.smart_gym.profile.internal.mapper.BodyMetricMapper;
import com.jaxon.smart_gym.profile.internal.service.*;

class FitnessProfileQueryServiceTests {
    private static final long USER = 5001L;
    private static final LocalDate DATE = LocalDate.of(2026, 11, 22);
    private final HealthProfileService profiles = mock(HealthProfileService.class);
    private final BodyMetricMapper metrics = mock(BodyMetricMapper.class);
    private final UserEquipmentService equipment = mock(UserEquipmentService.class);
    private final FitnessProfileQueryService service = new FitnessProfileQueryService(profiles, metrics, equipment);
    @BeforeAll static void metadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "profile-test"), BodyMetric.class);
    }
    @BeforeEach void setup() {
        when(profiles.listHealthConstraints(USER)).thenReturn(List.of());
        when(equipment.getConfiguration(USER)).thenReturn(new UserEquipmentResponse(false, List.of()));
    }
    @ParameterizedTest @NullSource @ValueSource(longs = {0, -1})
    void rejectsInvalidTrustedIdentityBeforeAnyRead(Long user) {
        assertThrows(IllegalStateException.class, () -> service.query(user, DATE));
        verifyNoInteractions(profiles, metrics, equipment);
    }
    @Test void rejectsMissingReferenceDateBeforeAnyRead() {
        assertThrows(IllegalStateException.class, () -> service.query(USER, null));
        verifyNoInteractions(profiles, metrics, equipment);
    }
    @Test void missingDataKeepsUnknownNumbersAndUnconfiguredEquipment() {
        var result = service.query(USER, DATE);
        assertFalse(result.profileAvailable());
        assertNull(result.age()); assertNull(result.gender()); assertNull(result.heightCm()); assertNull(result.weightKg());
        assertNull(result.weeklyTrainingDays()); assertNull(result.maxSessionMinutes()); assertNull(result.weightMeasuredAtUtc());
        assertEquals("UNAVAILABLE", result.weightSource());
        assertTrue(result.goals().isEmpty()); assertTrue(result.healthConstraints().isEmpty());
        assertFalse(result.equipmentConfigured()); assertTrue(result.availableEquipment().isEmpty());
        verify(profiles).getProfile(USER); verify(profiles).listHealthConstraints(USER); verify(equipment).getConfiguration(USER);
    }
    @Test void latestMetricWinsOverProfileAndCarriesActualMeasurementTime() {
        when(profiles.getProfile(USER)).thenReturn(profile(LocalDate.of(1998, 11, 23), new BigDecimal("70"), List.of("STRENGTH")));
        var metric = metric("68.25"); when(metrics.selectOne(any())).thenReturn(metric);
        var result = service.query(USER, DATE);
        assertTrue(result.profileAvailable()); assertEquals(27, result.age());
        assertEquals(new BigDecimal("68.25"), result.weightKg());
        assertEquals("BODY_METRIC", result.weightSource()); assertEquals(metric.getMeasuredAt(), result.weightMeasuredAtUtc());
        assertEquals(4, result.weeklyTrainingDays()); assertEquals(45, result.maxSessionMinutes());
        assertEquals(List.of("STRENGTH"), result.goals());
    }
    @Test void profileWeightFallbackHasNoFabricatedMeasurementTime() {
        when(profiles.getProfile(USER)).thenReturn(profile(null, new BigDecimal("70"), null));
        var result = service.query(USER, DATE);
        assertEquals(new BigDecimal("70"), result.weightKg());
        assertEquals("MEMBER_PROFILE", result.weightSource()); assertNull(result.weightMeasuredAtUtc());
        assertTrue(result.goals().isEmpty());
    }
    @Test void nullMetricWeightFallsBackToProfileRatherThanErasingIt() {
        when(profiles.getProfile(USER)).thenReturn(profile(null, new BigDecimal("70"), List.of()));
        when(metrics.selectOne(any())).thenReturn(new BodyMetric());
        assertEquals("MEMBER_PROFILE", service.query(USER, DATE).weightSource());
    }
    @Test void missingBaseProfileDoesNotEraseExistingMetricConstraintsOrEquipment() {
        when(metrics.selectOne(any())).thenReturn(metric("68.25"));
        when(profiles.listHealthConstraints(USER)).thenReturn(List.of(constraint(null, null, "existing-limit")));
        when(equipment.getConfiguration(USER)).thenReturn(new UserEquipmentResponse(true,
                List.of(new UserEquipmentResponse.EquipmentItem(2L, "哑铃", 2, "ACTIVE"))));
        var result = service.query(USER, DATE);
        assertFalse(result.profileAvailable()); assertNotNull(result.weightKg());
        assertEquals(1, result.healthConstraints().size()); assertEquals(1, result.availableEquipment().size());
    }
    @ParameterizedTest @CsvSource({"1998-11-21,28", "1998-11-22,28", "1998-11-23,27", "2026-11-22,0"})
    void calculatesAgeOnReferenceDate(String birth, int expected) {
        when(profiles.getProfile(USER)).thenReturn(profile(LocalDate.parse(birth), null, List.of()));
        assertEquals(expected, service.query(USER, DATE).age());
    }
    @ParameterizedTest @NullSource @ValueSource(strings = {"2026-11-23"})
    void missingOrFutureBirthDateRemainsUnknown(String birth) {
        when(profiles.getProfile(USER)).thenReturn(profile(birth == null ? null : LocalDate.parse(birth), null, List.of()));
        assertNull(service.query(USER, DATE).age());
    }
    static Stream<Arguments> validity() {
        return Stream.of(Arguments.of(null, null, true), Arguments.of("2026-11-22", null, true),
                Arguments.of(null, "2026-11-22", true), Arguments.of("2026-11-22", "2026-11-22", true),
                Arguments.of("2026-11-21", "2026-11-23", true), Arguments.of("2026-11-23", null, false),
                Arguments.of(null, "2026-11-21", false), Arguments.of("2026-11-23", "2026-11-21", false));
    }
    @ParameterizedTest @MethodSource("validity")
    void filtersConstraintDatesWithInclusiveBoundaries(String start, String end, boolean expected) {
        when(profiles.listHealthConstraints(USER)).thenReturn(List.of(constraint(start, end, "synthetic-limit")));
        var result = service.query(USER, DATE);
        assertEquals(expected ? 1 : 0, result.healthConstraints().size());
        if (expected) assertEquals("synthetic-limit", result.healthConstraints().getFirst().description());
    }
    @Test void onlyActiveEquipmentIsReturnedWithoutLosingConfiguredFlagOrQuantity() {
        when(equipment.getConfiguration(USER)).thenReturn(new UserEquipmentResponse(true, List.of(
                new UserEquipmentResponse.EquipmentItem(2L, "哑铃", 4, "ACTIVE"),
                new UserEquipmentResponse.EquipmentItem(3L, "停用器械", 2, "INACTIVE"))));
        var result = service.query(USER, DATE);
        assertTrue(result.equipmentConfigured()); assertEquals(1, result.availableEquipment().size());
        assertEquals(4, result.availableEquipment().getFirst().quantity());
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void explicitEmptyAndNeverConfiguredEquipmentRemainDistinct(boolean configured) {
        when(equipment.getConfiguration(USER)).thenReturn(new UserEquipmentResponse(configured, List.of()));
        var result = service.query(USER, DATE);
        assertEquals(configured, result.equipmentConfigured()); assertTrue(result.availableEquipment().isEmpty());
    }
    @Test @SuppressWarnings({"rawtypes", "unchecked"})
    void metricQueryScopesOwnerExcludesNullWeightsAndUsesStableLatestOrdering() {
        service.query(USER, DATE);
        ArgumentCaptor<LambdaQueryWrapper<BodyMetric>> capture = ArgumentCaptor.forClass((Class) LambdaQueryWrapper.class);
        verify(metrics).selectOne(capture.capture());
        var wrapper = capture.getValue(); String sql = wrapper.getSqlSegment().toLowerCase(Locale.ROOT);
        assertTrue(sql.contains("user_id ="), sql); assertTrue(sql.contains("weight_kg is not null"), sql);
        assertTrue(sql.contains("order by measured_at desc,id desc"), sql); assertTrue(sql.endsWith("limit 1"), sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue(USER));
        assertEquals(1, wrapper.getParamNameValuePairs().size());
    }
    private BodyMetric metric(String weight) {
        var metric = new BodyMetric(); metric.setWeightKg(new BigDecimal(weight)); metric.setMeasuredAt(DATE.minusDays(3).atTime(8, 15)); return metric;
    }
    private MemberProfileView profile(LocalDate birth, BigDecimal weight, List<String> goals) {
        return new MemberProfileView(USER, "FEMALE", birth, new BigDecimal("168"), weight, "BEGINNER", 4, 45,
                goals, "private-medical-notice", "private-note", OffsetDateTime.now(ZoneOffset.UTC));
    }
    private HealthConstraint constraint(String start, String end, String description) {
        var item = new HealthConstraint(); item.setStartedOn(start == null ? null : LocalDate.parse(start));
        item.setEndedOn(end == null ? null : LocalDate.parse(end)); item.setConstraintType("INJURY");
        item.setBodyPart("KNEE"); item.setSeverity("MILD"); item.setDescription(description); return item;
    }
}
