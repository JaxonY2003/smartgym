package com.jaxon.smart_gym.agent.internal.tool;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.dao.DataAccessResourceFailureException;

import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.PageResponse;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutSessionResponse;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

class RecentWorkoutQueryServiceTests {

    private WorkoutServiceStub workoutService;
    private RecentWorkoutQueryService queryService;

    @BeforeEach
    void setUp() {
        workoutService = new WorkoutServiceStub();
        queryService = new RecentWorkoutQueryService(workoutService);
    }

    @Test
    void usesSevenDayWindowAndFiveItemDefault() {
        OffsetDateTime startedAt = OffsetDateTime.of(2026, 11, 18, 2, 30, 0, 0, ZoneOffset.UTC);
        workoutService.response = page(
                List.of(session(81L, startedAt, 47L, new BigDecimal("1250.50"))),
                1L);

        RecentWorkoutQueryService.Result result = queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                null,
                null);

        assertEquals(new Request(1001L, LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 20),
                "COMPLETED", 1L, 5L), workoutService.requests.getFirst());
        assertEquals(LocalDate.of(2026, 11, 14), result.from());
        assertEquals(LocalDate.of(2026, 11, 20), result.to());
        assertEquals("UTC", result.queryTimezone());
        assertEquals("COMPLETED", result.sessionStatus());
        assertEquals(1L, result.total());
        assertEquals(1, result.returnedCount());
        assertFalse(result.truncated());

        RecentWorkoutQueryService.Item item = result.items().getFirst();
        assertEquals(81L, item.sessionId());
        assertEquals(startedAt, item.startedAt());
        assertEquals(47L, item.durationMinutes());
        assertEquals(new BigDecimal("1250.50"), item.totalVolumeKg());
    }

    @Test
    void acceptsConfiguredInclusiveBounds() {
        workoutService.response = page(
                List.of(session(71L, OffsetDateTime.of(2026, 11, 20, 0, 30, 0, 0, ZoneOffset.UTC),
                        20L, BigDecimal.ZERO)),
                1L);

        RecentWorkoutQueryService.Result oneDay = queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                1,
                1);

        RecentWorkoutQueryService.Result maximumWindow = queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                30,
                10);

        assertEquals(LocalDate.of(2026, 11, 20), oneDay.from());
        assertEquals(LocalDate.of(2026, 11, 20), oneDay.to());
        assertEquals(1, oneDay.returnedCount());

        assertEquals(LocalDate.of(2026, 10, 22), maximumWindow.from());
        assertEquals(LocalDate.of(2026, 11, 20), maximumWindow.to());
        assertEquals(1, maximumWindow.returnedCount());

        assertEquals(new Request(1001L, LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 20),
                "COMPLETED", 1L, 1L), workoutService.requests.get(0));
        assertEquals(new Request(1001L, LocalDate.of(2026, 10, 22), LocalDate.of(2026, 11, 20),
                "COMPLETED", 1L, 10L), workoutService.requests.get(1));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 31, -1, Integer.MIN_VALUE, Integer.MAX_VALUE})
    void rejectsLookbackDaysOutsideServerBounds(int invalidDays) {
        BusinessException error = assertThrows(BusinessException.class, () -> queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                invalidDays,
                5));

        assertEquals("VALIDATION_ERROR", error.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        assertTrue(workoutService.requests.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 11, -1, Integer.MIN_VALUE, Integer.MAX_VALUE})
    void rejectsLimitOutsideServerBounds(int invalidLimit) {
        BusinessException error = assertThrows(BusinessException.class, () -> queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                7,
                invalidLimit));

        assertEquals("VALIDATION_ERROR", error.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        assertTrue(workoutService.requests.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            ",",
            "0,",
            "-1,",
    })
    void rejectsMissingOrInvalidTrustedUser(Long trustedUserId) {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> queryService.query(
                trustedUserId,
                LocalDate.of(2026, 11, 20),
                7,
                5));

        assertEquals("缺少服务端查询上下文", error.getMessage());
        assertTrue(workoutService.requests.isEmpty());
    }

    @Test
    void emptyHistoryIsNotTreatedAsTruncated() {
        workoutService.response = page(List.of(), 0L);

        RecentWorkoutQueryService.Result result = queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                7,
                5);

        assertTrue(result.items().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(0, result.returnedCount());
        assertFalse(result.truncated());
    }

    @Test
    void keepsTotalAndTruncationMarkerWhenMoreSessionsMatch() {
        List<WorkoutSessionResponse> firstFive = List.of(
                session(101L, OffsetDateTime.of(2026, 11, 20, 1, 0, 0, 0, ZoneOffset.UTC), 30L, BigDecimal.ZERO),
                session(102L, OffsetDateTime.of(2026, 11, 19, 2, 0, 0, 0, ZoneOffset.UTC), 31L, null),
                session(103L, OffsetDateTime.of(2026, 11, 18, 3, 0, 0, 0, ZoneOffset.UTC), null, new BigDecimal("1")),
                session(104L, OffsetDateTime.of(2026, 11, 17, 4, 0, 0, 0, ZoneOffset.UTC), 33L, new BigDecimal("2")),
                session(105L, OffsetDateTime.of(2026, 11, 16, 5, 0, 0, 0, ZoneOffset.UTC), 34L, new BigDecimal("3")));
        workoutService.response = page(firstFive, 12L);

        RecentWorkoutQueryService.Result result = queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                7,
                5);

        assertEquals(12L, result.total());
        assertEquals(5, result.returnedCount());
        assertTrue(result.truncated());
        assertEquals(List.of(101L, 102L, 103L, 104L, 105L),
                result.items().stream().map(RecentWorkoutQueryService.Item::sessionId).toList());
    }

    @Test
    void preservesNullAndZeroTrainingMetricsWithoutSensitiveFields() {
        workoutService.response = page(
                List.of(session(201L, OffsetDateTime.of(2026, 11, 19, 12, 0, 0, 0, ZoneOffset.UTC),
                        null, BigDecimal.ZERO)),
                1L);

        RecentWorkoutQueryService.Result result = queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                7,
                5);

        RecentWorkoutQueryService.Item item = result.items().getFirst();
        assertEquals(201L, item.sessionId());
        assertEquals(OffsetDateTime.of(2026, 11, 19, 12, 0, 0, 0, ZoneOffset.UTC), item.startedAt());
        assertNull(item.durationMinutes());
        assertEquals(BigDecimal.ZERO, item.totalVolumeKg());
    }

    @Test
    void propagatesWorkoutServiceFailureInsteadOfReturningEmptyResult() {
        RuntimeException databaseFailure = new IllegalStateException("database unavailable");
        workoutService.failure = databaseFailure;

        RuntimeException error = assertThrows(RuntimeException.class, () -> queryService.query(
                1001L,
                LocalDate.of(2026, 11, 20),
                7,
                5));

        assertSame(databaseFailure, error);
    }

    @Test
    void rejectsMissingReferenceDateBeforeCallingTheBusinessService() {
        assertThrows(IllegalStateException.class,
                () -> queryService.query(1001L, null, 7, 5));
        assertTrue(workoutService.requests.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            "2027-01-03,7,2026-12-28",
            "2028-03-01,2,2028-02-29",
            "2026-03-01,2,2026-02-28"
    })
    void computesCalendarWindowsAcrossYearAndLeapDay(
            String reference, int days, String expectedFrom) {
        var date = LocalDate.parse(reference);
        var result = queryService.query(1001L, date, days, 5);

        assertEquals(LocalDate.parse(expectedFrom), result.from());
        assertEquals(date, result.to());
        assertEquals(1, workoutService.requests.size());
        assertEquals(new Request(1001L, LocalDate.parse(expectedFrom), date,
                "COMPLETED", 1L, 5L), workoutService.requests.getFirst());
    }

    @Test
    void appliesDefaultDaysWithoutOverwritingAnExplicitLimit() {
        queryService.query(1001L, LocalDate.of(2026, 11, 20), null, 2);

        assertEquals(List.of(new Request(1001L,
                LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 20),
                "COMPLETED", 1L, 2L)), workoutService.requests);
    }

    @Test
    void appliesDefaultLimitWithoutOverwritingExplicitDays() {
        queryService.query(1001L, LocalDate.of(2026, 11, 20), 3, null);

        assertEquals(List.of(new Request(1001L,
                LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 20),
                "COMPLETED", 1L, 5L)), workoutService.requests);
    }

    @Test
    void serializesOnlyThePermittedSummaryFields() {
        workoutService.response = page(List.of(session(201L,
                OffsetDateTime.parse("2026-11-19T12:00:00Z"),
                45L, new BigDecimal("1200.50"))), 1L);
        var result = queryService.query(1001L, LocalDate.of(2026, 11, 20), 7, 5);
        var mapper = JsonMapper.builder().build();
        String json = mapper.writeValueAsString(result);
        var root = mapper.readTree(json);
        var item = root.path("items").get(0);

        assertEquals(Set.of("from", "to", "queryTimezone", "sessionStatus",
                "total", "returnedCount", "truncated", "items"),
                root.properties().stream().map(java.util.Map.Entry::getKey)
                        .collect(Collectors.toSet()));
        assertEquals(Set.of("sessionId", "startedAt", "durationMinutes", "totalVolumeKg"),
                item.properties().stream().map(java.util.Map.Entry::getKey)
                        .collect(Collectors.toSet()));
        for (String privateValue : List.of("训练备注", "组备注", "轻微不适", "KNEE", "深蹲")) {
            assertFalse(json.contains(privateValue), json);
        }
    }

    @Test
    void keepsNullVolumeAndZeroDurationDistinct() {
        workoutService.response = page(List.of(session(201L,
                OffsetDateTime.parse("2026-11-19T12:00:00Z"), 0L, null)), 1L);

        var item = queryService.query(1001L, LocalDate.of(2026, 11, 20), 7, 5)
                .items().getFirst();

        assertEquals(0L, item.durationMinutes());
        assertNull(item.totalVolumeKg());
    }

    @Test
    void doesNotMarkAnExactlyFullPageAsTruncated() {
        workoutService.response = page(List.of(session(201L,
                OffsetDateTime.parse("2026-11-19T12:00:00Z"), 45L, BigDecimal.ZERO)), 1L);

        var result = queryService.query(1001L, LocalDate.of(2026, 11, 20), 7, 1);

        assertEquals(1L, result.total());
        assertEquals(1, result.returnedCount());
        assertFalse(result.truncated());
    }

    @Test
    void preservesLargeTotalsWithoutIntegerOverflow() {
        workoutService.response = page(List.of(), (long) Integer.MAX_VALUE + 10L);

        var result = queryService.query(1001L, LocalDate.of(2026, 11, 20), 7, 5);

        assertEquals((long) Integer.MAX_VALUE + 10L, result.total());
        assertTrue(result.truncated());
    }

    @Test
    void passesEachTrustedUserWithoutKeepingIdentityOnTheSingleton() {
        var reference = LocalDate.of(2026, 11, 20);
        queryService.query(1001L, reference, 7, 5);
        queryService.query(2002L, reference, 7, 5);
        queryService.query(1001L, reference, 7, 5);

        assertEquals(List.of(1001L, 2002L, 1001L), workoutService.requests.stream()
                .map(Request::userId).toList());
    }

    @Test
    void propagatesDatabaseExceptionsWithTheirOriginalCause() {
        var cause = new java.sql.SQLException("test database is unavailable");
        var failure = new DataAccessResourceFailureException("query failed", cause);
        workoutService.failure = failure;

        var actual = assertThrows(DataAccessResourceFailureException.class,
                () -> queryService.query(1001L, LocalDate.of(2026, 11, 20), 7, 5));

        assertSame(failure, actual);
        assertSame(cause, actual.getCause());
        assertEquals(1, workoutService.requests.size());
    }

    private WorkoutSessionResponse session(
            Long id,
            OffsetDateTime startedAt,
            Long durationMinutes,
            BigDecimal totalVolumeKg) {

        return new WorkoutSessionResponse(
                id,
                31L,
                41L,
                "COMPLETED",
                startedAt,
                startedAt.plusMinutes(45),
                durationMinutes,
                totalVolumeKg,
                6,
                "KNEE",
                2,
                "训练备注",
                List.of(new WorkoutSessionResponse.WorkoutSetResponse(
                        901L, 11L, "深蹲", 1, new BigDecimal("50"), 8, true, 60,
                        new BigDecimal("7"), "组备注")),
                List.of(new WorkoutSessionResponse.WorkoutFeedbackResponse(
                        911L, 6, "KNEE", 2, "轻微不适", true,
                        startedAt.plusMinutes(50), startedAt.plusMinutes(50))),
                startedAt,
                startedAt.plusMinutes(50));
    }

    private PageResponse<WorkoutSessionResponse> page(
            List<WorkoutSessionResponse> items,
            long total) {

        return PageResponse.of(items, 1L, items.size(), total);
    }

    private record Request(
            Long userId,
            LocalDate from,
            LocalDate to,
            String status,
            long page,
            long pageSize) {
    }

    private static final class WorkoutServiceStub extends WorkoutService {
        private WorkoutServiceStub() {
            super(null, null, null, null, null, null, null, null, null);
        }

        private final List<Request> requests = new ArrayList<>();
        private PageResponse<WorkoutSessionResponse> response = page(List.of(), 0L);
        private RuntimeException failure;

        @Override
        public PageResponse<WorkoutSessionResponse> listSessions(
                Long userId,
                LocalDate from,
                LocalDate to,
                String status,
                long page,
                long pageSize) {

            requests.add(new Request(userId, from, to, status, page, pageSize));

            if (failure != null) {
                throw failure;
            }

            return response;
        }

        private static PageResponse<WorkoutSessionResponse> page(
                List<WorkoutSessionResponse> items,
                long total) {

            return PageResponse.of(items, 1L, items.size(), total);
        }
    }
}
