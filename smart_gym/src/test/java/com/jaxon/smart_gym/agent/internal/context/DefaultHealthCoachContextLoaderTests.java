package com.jaxon.smart_gym.agent.internal.context;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.mapper.BodyMetricMapper;
import com.jaxon.smart_gym.profile.internal.service.HealthProfileService;
import com.jaxon.smart_gym.profile.internal.service.UserEquipmentService;
import com.jaxon.smart_gym.workout.internal.entity.WorkoutSession;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSessionMapper;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSetRecordMapper;

class DefaultHealthCoachContextLoaderTests {

    private UserEquipmentService equipmentService;
    private HealthProfileService profileService;
    private DefaultHealthCoachContextLoader loader;

    @BeforeEach
    void setUp() {
        equipmentService = mock(UserEquipmentService.class);
        profileService = mock(HealthProfileService.class);
        WorkoutSessionMapper sessions = mock(WorkoutSessionMapper.class);
        when(sessions.selectPage(any(), any())).thenReturn(new Page<WorkoutSession>(1, 10));
        when(profileService.listHealthConstraints(1001L)).thenReturn(List.of());
        loader = new DefaultHealthCoachContextLoader(
                new FitnessProfileQueryService(profileService, mock(BodyMetricMapper.class), equipmentService),
                sessions, mock(WorkoutSetRecordMapper.class));
    }

    @Test
    void passesActualQuantityAndExcludesInactiveCatalogEntries() {
        when(equipmentService.getConfiguration(1001L)).thenReturn(new UserEquipmentResponse(true, List.of(
                new UserEquipmentResponse.EquipmentItem(2L, "哑铃", 4, "ACTIVE"),
                new UserEquipmentResponse.EquipmentItem(5L, "弹力带", 2, "INACTIVE"))));

        HealthCoachContext context = load();

        assertTrue(context.equipmentConfigured());
        assertEquals(1, context.availableEquipment().size());
        assertEquals(4, context.availableEquipment().getFirst().quantity());
        assertEquals("哑铃", context.availableEquipment().getFirst().equipmentName());
        assertEquals(List.of(2L), context.availableEquipmentIds());
        verify(equipmentService).getConfiguration(1001L);
        verify(profileService).getProfile(1001L);
    }

    @Test
    void unconfiguredAndExplicitlyEmptyRemainDistinct() {
        when(equipmentService.getConfiguration(1001L))
                .thenReturn(new UserEquipmentResponse(false, List.of()));
        HealthCoachContext unconfigured = load();
        assertFalse(unconfigured.equipmentConfigured());
        assertTrue(unconfigured.availableEquipment().isEmpty());

        when(equipmentService.getConfiguration(1001L))
                .thenReturn(new UserEquipmentResponse(true, List.of()));
        HealthCoachContext empty = load();
        assertTrue(empty.equipmentConfigured());
        assertTrue(empty.availableEquipment().isEmpty());
    }

    @Test
    void filteringAllUnavailableEquipmentDoesNotEraseConfiguredState() {
        when(equipmentService.getConfiguration(1001L)).thenReturn(new UserEquipmentResponse(true, List.of(
                new UserEquipmentResponse.EquipmentItem(2L, "哑铃", 2, "INACTIVE"))));
        HealthCoachContext context = load();
        assertTrue(context.equipmentConfigured());
        assertTrue(context.availableEquipment().isEmpty());
    }

    @Test
    void planContextCombinesSharedProfileWithOwnedRecentExercisesAndRequestedDate() {
        var profiles = mock(FitnessProfileQueryService.class);
        var sessions = mock(WorkoutSessionMapper.class);
        var sets = mock(WorkoutSetRecordMapper.class);
        var snapshot = com.jaxon.smart_gym.agent.internal.support.FitnessProfileTestFixtures.snapshot(true);
        var date = LocalDate.of(2099, 1, 1);
        when(profiles.query(1001L, date)).thenReturn(snapshot);
        var session = new WorkoutSession(); session.setId(55L);
        var page = new Page<WorkoutSession>(1, 10); page.setRecords(List.of(session));
        when(sessions.selectPage(any(), any())).thenReturn(page);
        var first = new com.jaxon.smart_gym.workout.internal.entity.WorkoutSetRecord(); first.setExerciseId(88L);
        var second = new com.jaxon.smart_gym.workout.internal.entity.WorkoutSetRecord(); second.setExerciseId(88L);
        when(sets.selectList(any())).thenReturn(List.of(first, second));
        var combined = new DefaultHealthCoachContextLoader(profiles, sessions, sets).load(1001L, date, "Asia/Shanghai");
        assertEquals(date, combined.targetDate()); assertEquals("Asia/Shanghai", combined.timezone());
        assertEquals(snapshot.weightKg(), combined.weightKg()); assertEquals(snapshot.weeklyTrainingDays(), combined.weeklyTrainingDays());
        assertEquals(snapshot.goals(), combined.goals()); assertEquals(snapshot.healthConstraints(), combined.healthConstraints());
        assertEquals(snapshot.availableEquipment(), combined.availableEquipment()); assertEquals(List.of(88L), combined.recentExerciseIds());
        verify(profiles).query(1001L, date);
    }

    private HealthCoachContext load() {
        return loader.load(1001L, LocalDate.of(2026, 11, 7), "Asia/Shanghai");
    }
}
